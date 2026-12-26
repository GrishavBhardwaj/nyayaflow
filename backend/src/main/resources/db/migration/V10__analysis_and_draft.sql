-- Milestone 5: does each source support its point, a neutral analysis, a critic, the judge's findings and the draft order.

-- ---- the judge's decision ----
ALTER TABLE finding ADD COLUMN answer text CHECK (answer IN ('YES','NO','OPEN'));   -- the judge's answer to the issue's question
-- What the case comes to. Only the judge can say it, and only after a finding on every issue.
CREATE TABLE case_decision (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), round_id uuid NOT NULL REFERENCES argument_round, version int NOT NULL,
  outcome text NOT NULL CHECK (outcome IN ('CONVICT','ACQUIT','DISMISS','PROCEED')),
  reason text NOT NULL CHECK (length(trim(reason)) > 0),
  finding_ids uuid[] NOT NULL DEFAULT '{}',           -- filled in by the database: the findings it rests on
  judge_id uuid NOT NULL REFERENCES app_user, recorded_at timestamptz NOT NULL DEFAULT now(), UNIQUE (round_id, version)
);
CREATE FUNCTION newest_round(c uuid) RETURNS uuid LANGUAGE sql STABLE AS $$ SELECT id FROM argument_round WHERE case_id = c ORDER BY version DESC LIMIT 1 $$;
CREATE FUNCTION latest_findings(r uuid) RETURNS uuid[] LANGUAGE sql STABLE AS $$
  SELECT coalesce(array_agg(f.id ORDER BY i.issue_no), '{}') FROM issue i JOIN LATERAL (SELECT id FROM finding WHERE issue_id = i.id ORDER BY version DESC LIMIT 1) f ON true WHERE i.round_id = r $$;
CREATE FUNCTION all_found(r uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT count(*) > 0 AND count(*) = cardinality(latest_findings(r)) FROM issue WHERE round_id = r $$;
CREATE FUNCTION decision_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.judge_id AND role = 'JUDGE' AND active) THEN RAISE EXCEPTION 'only a judge can decide'; END IF;
  IF NOT all_found(NEW.round_id) THEN RAISE EXCEPTION 'the judge must record a finding on every issue first'; END IF;
  NEW.finding_ids := latest_findings(NEW.round_id);
  RETURN NEW;
END $$;
CREATE TRIGGER decision_guard BEFORE INSERT ON case_decision FOR EACH ROW EXECUTE FUNCTION decision_guard();
CREATE TRIGGER decision_frozen BEFORE UPDATE OR DELETE ON case_decision FOR EACH ROW EXECUTE FUNCTION refuse_change();
-- A decision stands only while it is the latest and no finding under it has changed.
CREATE FUNCTION decision_stands(d uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT coalesce((SELECT c.finding_ids = latest_findings(c.round_id) AND NOT EXISTS (SELECT FROM case_decision n WHERE n.round_id = c.round_id AND n.version > c.version) FROM case_decision c WHERE c.id = d), false) $$;

-- ---- new steps ----
DO $$ DECLARE c text; BEGIN
  FOR c IN SELECT conname FROM pg_constraint WHERE conrelid = 'agent_run'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%stage%' LOOP EXECUTE format('ALTER TABLE agent_run DROP CONSTRAINT %I', c); END LOOP;
END $$;
ALTER TABLE agent_run ADD COLUMN decision_id uuid REFERENCES case_decision,
  ADD CHECK (stage IN ('FRAME','RESEARCH','DRAFT','LEAD','REBUTTAL','SUPPORT','ANALYSIS','ANALYSIS_CHECK','CRITIC','ORDER','ORDER_CHECK')),
  ADD CHECK ((round_id IS NULL) = (stage IS NULL)),
  ADD CHECK (stage IS NULL OR (stage IN ('RESEARCH','DRAFT','LEAD','REBUTTAL','SUPPORT')) = (side IS NOT NULL)),
  ADD CHECK (coalesce(stage IN ('ORDER','ORDER_CHECK'), false) = (decision_id IS NOT NULL));
DROP INDEX one_live_run_per_stage;
CREATE UNIQUE INDEX one_live_run_per_stage ON agent_run (round_id, stage, coalesce(side, ''), coalesce(decision_id, '00000000-0000-0000-0000-000000000000')) WHERE round_id IS NOT NULL AND status IN ('PREPARED','IMPORTED');

-- Whose work each step may use. The two teams still see only what they saw before; the neutral steps come after them.
CREATE OR REPLACE FUNCTION teams_apart() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE me agent_run; other agent_run; may text[];
BEGIN
  SELECT * INTO me FROM agent_run WHERE id = NEW.run_id;
  SELECT * INTO other FROM agent_run WHERE id = NEW.uses_run_id;
  IF me.round_id IS NULL OR me.round_id IS DISTINCT FROM other.round_id OR other.status <> 'IMPORTED' THEN RAISE EXCEPTION 'a step may use only finished work from its own round'; END IF;
  may := CASE me.stage WHEN 'RESEARCH' THEN '{FRAME}' WHEN 'DRAFT' THEN '{FRAME,RESEARCH}' WHEN 'LEAD' THEN '{FRAME,RESEARCH,DRAFT}' WHEN 'REBUTTAL' THEN '{FRAME,LEAD}'
    WHEN 'SUPPORT' THEN '{FRAME,LEAD,REBUTTAL}' WHEN 'ANALYSIS' THEN '{FRAME,LEAD,REBUTTAL,SUPPORT}' WHEN 'ANALYSIS_CHECK' THEN '{FRAME,ANALYSIS}'
    WHEN 'CRITIC' THEN '{FRAME,LEAD,REBUTTAL,SUPPORT,ANALYSIS,ANALYSIS_CHECK}' WHEN 'ORDER' THEN '{FRAME,LEAD,REBUTTAL,ANALYSIS}' WHEN 'ORDER_CHECK' THEN '{FRAME,ORDER}' ELSE '{}' END::text[];
  IF NOT other.stage = ANY (may) THEN RAISE EXCEPTION '% may not use the work of %', me.stage, other.stage; END IF;
  IF me.side IS NOT NULL AND other.side IS NOT NULL AND other.side <> me.side AND NOT (me.stage IN ('REBUTTAL','SUPPORT') AND other.stage = 'LEAD') THEN
    RAISE EXCEPTION 'one side may see only the other side''s final argument, and only for its rebuttal';
  END IF;
  IF me.stage = 'ORDER_CHECK' AND other.stage = 'ORDER' AND other.decision_id IS DISTINCT FROM me.decision_id THEN RAISE EXCEPTION 'that draft rests on another decision'; END IF;
  RETURN NEW;
END $$;

-- ---- a finding comes after the analysis and is on the newest round ----
CREATE OR REPLACE FUNCTION finding_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE i issue; proposed text;
BEGIN
  NEW.recorded_tx := pg_current_xact_id();
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.judge_id AND role = 'JUDGE' AND active) THEN RAISE EXCEPTION 'only a judge can record a finding'; END IF;
  SELECT * INTO i FROM issue WHERE id = NEW.issue_id;
  IF i.round_id IS NOT NULL THEN
    IF NEW.answer IS NULL THEN RAISE EXCEPTION 'a finding answers the question'; END IF;
    IF i.round_id <> newest_round(i.case_id) THEN RAISE EXCEPTION 'this issue belongs to an older round'; END IF;
    IF NOT EXISTS (SELECT FROM agent_run WHERE round_id = i.round_id AND stage = 'CRITIC' AND status = 'IMPORTED') THEN RAISE EXCEPTION 'the analysis is not finished'; END IF;
    SELECT content->>'answer' INTO proposed FROM analysis WHERE issue_id = i.id;
    IF NEW.response = 'AGREE' AND NEW.answer IS DISTINCT FROM proposed OR NEW.response = 'DISAGREE' AND NEW.answer = proposed THEN RAISE EXCEPTION 'the answer does not fit the response'; END IF;
  END IF;
  RETURN NEW;
END $$;

-- ---- analysis, critic, and the parts of a draft order ----
CREATE UNIQUE INDEX one_analysis_per_issue ON analysis (issue_id);
CREATE TRIGGER analysis_frozen BEFORE UPDATE OR DELETE ON analysis FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TABLE order_part (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), agent_run_id uuid NOT NULL REFERENCES agent_run, sort_no int NOT NULL,
  kind text NOT NULL CHECK (kind IN ('FACTS','REASONS','DIRECTIONS','OPTION')), issue_id uuid REFERENCES issue,
  content jsonb NOT NULL DEFAULT '{}', UNIQUE (agent_run_id, sort_no), CHECK ((kind = 'REASONS') = (issue_id IS NOT NULL))
);
CREATE TRIGGER order_part_frozen BEFORE UPDATE OR DELETE ON order_part FOR EACH ROW EXECUTE FUNCTION refuse_change();
ALTER TABLE critic_note ADD COLUMN round_id uuid REFERENCES argument_round, ADD COLUMN issue_id uuid REFERENCES issue, ADD COLUMN defence text, ADD COLUMN refs jsonb NOT NULL DEFAULT '[]', ADD COLUMN sort_no int NOT NULL DEFAULT 0,
  ADD CHECK (kind IN ('UNSUPPORTED','WRONG_CITATION','MISSED_ARGUMENT','MISSED_DEFENCE','ONE_SIDED','PERSON_COMMENT')),
  ADD CHECK (kind NOT IN ('UNSUPPORTED','WRONG_CITATION','PERSON_COMMENT') OR claim_id IS NOT NULL), ADD CHECK (kind <> 'MISSED_DEFENCE' OR defence IS NOT NULL);
CREATE TRIGGER critic_note_frozen BEFORE UPDATE OR DELETE ON critic_note FOR EACH ROW EXECUTE FUNCTION refuse_change();
-- The critic must say something about every issue and every defence, so silence cannot pass for approval.
CREATE TABLE critic_check (
  round_id uuid NOT NULL REFERENCES argument_round, kind text NOT NULL CHECK (kind IN ('ISSUE','DEFENCE')), key text NOT NULL,
  ok boolean NOT NULL, reason text NOT NULL, PRIMARY KEY (round_id, kind, key)
);
CREATE TRIGGER critic_check_frozen BEFORE UPDATE OR DELETE ON critic_check FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- ---- step 3 of the citation gate: does the source support the point? ----
DO $$ DECLARE c text; BEGIN
  FOR c IN SELECT conname FROM pg_constraint WHERE conrelid = 'claim'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%num_nonnulls%' LOOP EXECUTE format('ALTER TABLE claim DROP CONSTRAINT %I', c); END LOOP;
END $$;
ALTER TABLE claim ADD COLUMN order_part_id uuid REFERENCES order_part, ADD COLUMN part text,
  ADD CONSTRAINT claim_one_home CHECK (num_nonnulls(argument_id, analysis_id, order_part_id) = 1),
  ADD COLUMN whole text NOT NULL DEFAULT 'UNCHECKED' CHECK (whole IN ('UNCHECKED','YES','NO','RESOLVED_BY_PERSON')),   -- all its sources together
  ADD COLUMN whole_note text;
ALTER TABLE citation ADD COLUMN sort_no int NOT NULL DEFAULT 0, ADD COLUMN support_note text, ADD COLUMN finding_id uuid REFERENCES finding;
ALTER TABLE citation DROP CONSTRAINT citation_one_target;
ALTER TABLE citation ADD CONSTRAINT citation_one_target CHECK (num_nonnulls(span_key, passage_id, field_id, check_id, finding_id) = CASE WHEN problem IS NULL THEN 1 ELSE 0 END);

-- A person may overrule the support checker, one claim at a time, with a reason. Nobody may overrule a wrong quote.
CREATE TABLE support_resolution (
  claim_id uuid PRIMARY KEY REFERENCES claim, reason text NOT NULL CHECK (length(trim(reason)) > 0),
  person uuid NOT NULL REFERENCES app_user, at timestamptz NOT NULL DEFAULT now(),
  resolved_tx xid8 NOT NULL DEFAULT pg_current_xact_id() CONSTRAINT one_resolution_at_a_time UNIQUE
);
CREATE FUNCTION resolution_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.resolved_tx := pg_current_xact_id();
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.person AND role IN ('JUDGE','LAWYER') AND active) THEN RAISE EXCEPTION 'only a judge or a lawyer can settle this'; END IF;
  IF NOT coalesce((SELECT bool_and(quote_matches) FROM citation WHERE claim_id = NEW.claim_id), false) THEN RAISE EXCEPTION 'a source that is missing or misquoted cannot be waved through'; END IF;
  IF NOT EXISTS (SELECT FROM claim WHERE id = NEW.claim_id AND whole IN ('YES','NO') AND blocked) THEN RAISE EXCEPTION 'there is nothing to settle on this point'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER resolution_guard BEFORE INSERT ON support_resolution FOR EACH ROW EXECUTE FUNCTION resolution_guard();
CREATE TRIGGER resolution_frozen BEFORE UPDATE OR DELETE ON support_resolution FOR EACH ROW EXECUTE FUNCTION refuse_change();

CREATE FUNCTION support_step(was text, now text, c uuid) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF was = now THEN RETURN; END IF;
  IF now = 'RESOLVED_BY_PERSON' AND NOT EXISTS (SELECT FROM support_resolution WHERE claim_id = c) THEN RAISE EXCEPTION 'only a person''s recorded decision can settle this'; END IF;
  IF now = 'YES' AND was <> 'UNCHECKED' OR now = 'UNCHECKED' THEN RAISE EXCEPTION 'a support check cannot be undone'; END IF;
END $$;
CREATE OR REPLACE FUNCTION citation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NOT (SELECT blocked FROM claim WHERE id = NEW.claim_id) THEN RAISE EXCEPTION 'this claim has already been cleared'; END IF;
    NEW.supports := 'UNCHECKED';
  ELSE PERFORM support_step(OLD.supports, NEW.supports, NEW.claim_id); END IF;
  NEW.quote_matches := coalesce(CASE
    WHEN NEW.problem IS NOT NULL THEN false
    WHEN NEW.passage_id IS NOT NULL THEN quote_in(NEW.quote, (SELECT text FROM source_passage WHERE id = NEW.passage_id), 12)
    WHEN NEW.field_id IS NOT NULL THEN NEW.quote = (SELECT value FROM confirmed_fact WHERE field_id = NEW.field_id AND decision <> 'NOT_PRESENT')
    WHEN NEW.check_id IS NOT NULL THEN NEW.quote = (SELECT summary FROM check_result WHERE id = NEW.check_id)
    WHEN NEW.finding_id IS NOT NULL THEN NEW.quote = (SELECT finding FROM finding WHERE id = NEW.finding_id)
    ELSE quote_in(NEW.quote, (SELECT text FROM text_span WHERE page_id = NEW.page_id AND span_key = NEW.span_key), 2) END, false);
  RETURN NEW;
END $$;
CREATE FUNCTION sources_clear(c uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT count(*) > 0 AND bool_and(quote_matches AND supports IN ('YES','RESOLVED_BY_PERSON')) FROM citation WHERE claim_id = c $$;
CREATE OR REPLACE FUNCTION claim_cleared(c uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT sources_clear(c) AND (SELECT whole IN ('YES','RESOLVED_BY_PERSON') FROM claim WHERE id = c) $$;
CREATE OR REPLACE FUNCTION claim_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN PERFORM support_step(OLD.whole, NEW.whole, NEW.id); ELSE NEW.whole := 'UNCHECKED'; END IF;
  IF NOT NEW.blocked AND NOT (NEW.whole IN ('YES','RESOLVED_BY_PERSON') AND sources_clear(NEW.id)) THEN RAISE EXCEPTION 'a claim stays blocked until every citation is found, quoted correctly and supports it'; END IF;
  RETURN NEW;
END $$;
GRANT UPDATE (whole, whole_note) ON claim TO nyaya_app;
GRANT UPDATE (support_note) ON citation TO nyaya_app;

-- ---- the draft ----
ALTER TABLE draft_order ADD COLUMN round_id uuid REFERENCES argument_round, ADD COLUMN decision_id uuid REFERENCES case_decision, ADD COLUMN made_because text;
-- Findings appear only when the judge has recorded every one, and then only in the judge's own words.
CREATE OR REPLACE FUNCTION draft_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE now_round uuid := newest_round(NEW.case_id);
BEGIN
  IF (NEW.findings_text IS NOT NULL OR NEW.order_text IS NOT NULL) AND (
       NOT EXISTS (SELECT FROM issue WHERE case_id = NEW.case_id AND round_id IS NOT DISTINCT FROM now_round)
       OR EXISTS (SELECT FROM issue i WHERE i.case_id = NEW.case_id AND i.round_id IS NOT DISTINCT FROM now_round AND NOT EXISTS (SELECT FROM finding f WHERE f.issue_id = i.id))) THEN
    RAISE EXCEPTION 'the judge must record a finding on every issue first';
  END IF;
  IF now_round IS NOT NULL THEN
    IF NEW.round_id IS DISTINCT FROM now_round THEN RAISE EXCEPTION 'a draft belongs to the newest round'; END IF;
    IF NEW.findings_text IS NOT NULL AND (jsonb_array_length(NEW.findings_text) <> cardinality(latest_findings(now_round)) OR EXISTS (
         SELECT FROM jsonb_array_elements(NEW.findings_text) e WHERE NOT EXISTS (SELECT FROM finding f JOIN app_user u ON u.id = f.judge_id
           WHERE f.id = (e->>'id')::uuid AND f.id = ANY (latest_findings(now_round)) AND f.finding = e->>'finding' AND f.answer = e->>'answer' AND f.reason = e->>'reason'))) THEN
      RAISE EXCEPTION 'findings must be the judge''s own words';
    END IF;
    IF NEW.order_text IS NOT NULL AND (NEW.findings_text IS NULL OR NEW.decision_id IS NULL OR NOT decision_stands(NEW.decision_id)) THEN RAISE EXCEPTION 'an order needs the judge''s standing decision'; END IF;
  END IF;
  RETURN NEW;
END $$;
GRANT SELECT, INSERT ON case_decision, order_part, critic_check, support_resolution TO nyaya_app;

-- ---- limits for sentence and compensation, from the library. All unverified. ----
CREATE FUNCTION pg_temp.limit_rule(k text, t text, v jsonb, f date, src text, loc text, q text, n text DEFAULT NULL) RETURNS void LANGUAGE plpgsql AS $$
DECLARE pid uuid;
BEGIN
  SELECT p.id INTO pid FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key = src AND p.locator = loc;
  IF pid IS NULL OR NOT quote_in(q, (SELECT text FROM source_passage WHERE id = pid), 12) THEN RAISE EXCEPTION 'no such words in % %', src, loc; END IF;
  INSERT INTO legal_rule (rule_key, title, version, value, effective_from, passage_id, quote, note) VALUES (k, t, 1, v, f, pid, q, n);
END $$;
DO $law$ BEGIN
  PERFORM pg_temp.limit_rule('sentence_limits', 'Most a court may impose: two years, and a fine of twice the cheque', '{"max_months":24,"max_fine_times":2}', '2003-02-06', 'ni', 'Section 138', 'be punished with imprisonment for [a term which may be extended to two years’], or with fine which may extend to twice the amount of the cheque, or with both:', 'Two years replaced one year on 6 February 2003 (Act 55 of 2002).');
  PERFORM pg_temp.limit_rule('summary_trial_limit', 'One year at most after a summary trial', '{"max_months":12}', '2003-02-06', 'ni', 'Section 143', 'it shall be lawful for the Magistrate to pass a sentence of imprisonment for a term not exceeding one year and an amount of fine exceeding five thousand rupees:');
  PERFORM pg_temp.limit_rule('compensation_new', 'Compensation on conviction, new Code', '{}', '2024-07-01', 'bnss', 'Section 395', 'When a Court imposes a sentence, of which fine does not form a part, the Court may, when passing judgment, order the accused person to pay, by way of compensation, such amount as may be specified in the order', 'Where there is a fine, compensation comes out of the fine: sub-section (1)(b).');
  PERFORM pg_temp.limit_rule('compensation_old', 'Compensation on conviction, old Code', '{}', '1974-04-01', 'crpc', 'Section 357', 'When a Court imposes a sentence, of which fine does not form a part, the Court may, when passing judgment, order the accused person to pay, by way of compensation, such amount as may be specified in the order', 'Where there is a fine, compensation comes out of the fine: sub-section (1)(b).');
END $law$;
