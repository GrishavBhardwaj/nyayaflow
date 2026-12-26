-- Milestone 4: issues, two teams that work apart, and one rebuttal each.

-- One pass at arguing a case. A new pass keeps the old one.
CREATE TABLE argument_round (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file, version int NOT NULL,
  check_run_id uuid NOT NULL REFERENCES check_run,    -- the facts, dates and rules both teams argue from
  law jsonb,                                          -- the passages given to both teams, in order
  started_by uuid NOT NULL REFERENCES app_user, started_at timestamptz NOT NULL DEFAULT now(), UNIQUE (case_id, version)
);
ALTER TABLE agent_run ADD COLUMN round_id uuid REFERENCES argument_round,
  ADD COLUMN stage text CHECK (stage IN ('FRAME','RESEARCH','DRAFT','LEAD','REBUTTAL')),
  ADD COLUMN side text CHECK (side IN ('COMPLAINANT','ACCUSED')),
  ADD COLUMN refs jsonb,                              -- what each label in the job folder stands for
  ADD COLUMN files_given text[], ADD COLUMN agent_ref text,
  ADD CHECK ((round_id IS NULL) = (stage IS NULL)), ADD CHECK (stage IS NULL OR (stage = 'FRAME') = (side IS NULL)),
  ADD CHECK (round_id IS NULL OR status <> 'IMPORTED' OR agent_ref IS NOT NULL);
CREATE UNIQUE INDEX one_live_run_per_stage ON agent_run (round_id, stage, coalesce(side, '')) WHERE round_id IS NOT NULL AND status IN ('PREPARED','IMPORTED');
-- Every step gets a fresh agent, so nothing one side saw can be remembered by the other.
CREATE UNIQUE INDEX one_job_per_agent ON agent_run (agent_ref) WHERE round_id IS NOT NULL AND agent_ref IS NOT NULL;

-- Whose earlier work was put in a job folder. This is where the two teams are kept apart.
CREATE TABLE run_input (run_id uuid NOT NULL REFERENCES agent_run, uses_run_id uuid NOT NULL REFERENCES agent_run, PRIMARY KEY (run_id, uses_run_id));
CREATE FUNCTION teams_apart() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE me agent_run; other agent_run;
BEGIN
  SELECT * INTO me FROM agent_run WHERE id = NEW.run_id;
  SELECT * INTO other FROM agent_run WHERE id = NEW.uses_run_id;
  IF me.round_id IS NULL OR me.round_id IS DISTINCT FROM other.round_id OR other.status <> 'IMPORTED' THEN RAISE EXCEPTION 'a step may use only finished work from its own round'; END IF;
  IF other.side IS NOT NULL AND other.side <> me.side AND NOT (me.stage = 'REBUTTAL' AND other.stage = 'LEAD') THEN
    RAISE EXCEPTION 'one side may see only the other side''s final argument, and only for its rebuttal';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER teams_apart BEFORE INSERT ON run_input FOR EACH ROW EXECUTE FUNCTION teams_apart();
CREATE TRIGGER run_input_frozen BEFORE UPDATE OR DELETE ON run_input FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- ---- issues belong to a round ----
ALTER TABLE issue ADD COLUMN round_id uuid REFERENCES argument_round, ADD COLUMN why text, ADD COLUMN refs jsonb NOT NULL DEFAULT '[]';
ALTER TABLE issue DROP CONSTRAINT issue_case_id_issue_no_key;
CREATE UNIQUE INDEX issue_number ON issue (case_id, issue_no, coalesce(round_id, '00000000-0000-0000-0000-000000000000'));
-- A draft waits for a finding on every issue of the newest round.
CREATE OR REPLACE FUNCTION draft_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE now_round uuid := (SELECT id FROM argument_round WHERE case_id = NEW.case_id ORDER BY version DESC LIMIT 1);
BEGIN
  IF (NEW.findings_text IS NOT NULL OR NEW.order_text IS NOT NULL) AND (
       NOT EXISTS (SELECT FROM issue WHERE case_id = NEW.case_id AND round_id IS NOT DISTINCT FROM now_round)
       OR EXISTS (SELECT FROM issue i WHERE i.case_id = NEW.case_id AND i.round_id IS NOT DISTINCT FROM now_round AND NOT EXISTS (SELECT FROM finding f WHERE f.issue_id = i.id))) THEN
    RAISE EXCEPTION 'the judge must record a finding on every issue first';
  END IF;
  RETURN NEW;
END $$;

-- ---- arguments ----
ALTER TABLE argument ADD COLUMN stance text NOT NULL DEFAULT 'ARGUES' CHECK (stance IN ('ARGUES','CONCEDES')), ADD COLUMN gaps jsonb NOT NULL DEFAULT '[]';
CREATE UNIQUE INDEX one_argument_and_one_rebuttal ON argument (issue_id, side, is_rebuttal);
ALTER TABLE claim ADD COLUMN sort_no int NOT NULL DEFAULT 0, ADD COLUMN label text, ADD COLUMN defence text;
CREATE TABLE claim_answer (claim_id uuid NOT NULL REFERENCES claim, answers_claim uuid NOT NULL REFERENCES claim, PRIMARY KEY (claim_id, answers_claim));
-- Both sides on each of the seven defences. NOT_SUPPORTED is a proper answer; silence is not.
CREATE TABLE defence (
  round_id uuid NOT NULL REFERENCES argument_round,
  key text NOT NULL CHECK (key IN ('SECURITY_CHEQUE','NO_DEBT','SIGNATURE_DISPUTED','STOLEN_CHEQUE','PART_PAYMENT','NOTICE_NOT_SERVED','TIME_BARRED_DEBT')),
  side text NOT NULL CHECK (side IN ('COMPLAINANT','ACCUSED')), status text NOT NULL,
  issue_id uuid REFERENCES issue, reason text NOT NULL, PRIMARY KEY (round_id, key, side),
  CHECK (CASE side WHEN 'ACCUSED' THEN status IN ('ARGUED','NOT_SUPPORTED') ELSE status IN ('ANSWERED','NOT_ANSWERED') END)
);
CREATE TRIGGER round_kept BEFORE DELETE ON argument_round FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER issue_frozen BEFORE UPDATE OR DELETE ON issue FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER argument_frozen BEFORE UPDATE OR DELETE ON argument FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER defence_frozen BEFORE UPDATE OR DELETE ON defence FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER claim_answer_frozen BEFORE UPDATE OR DELETE ON claim_answer FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- ---- a citation may also point at a confirmed fact or a check, or record why it failed ----
DO $$ DECLARE c text; BEGIN
  FOR c IN SELECT conname FROM pg_constraint WHERE conrelid = 'citation'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%num_nonnulls%' LOOP EXECUTE format('ALTER TABLE citation DROP CONSTRAINT %I', c); END LOOP;
END $$;
ALTER TABLE citation ADD COLUMN field_id uuid REFERENCES extracted_field, ADD COLUMN check_id uuid REFERENCES check_result, ADD COLUMN problem text,
  ADD CONSTRAINT citation_one_target CHECK (num_nonnulls(span_key, passage_id, field_id, check_id) = CASE WHEN problem IS NULL THEN 1 ELSE 0 END);
CREATE OR REPLACE FUNCTION citation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NOT (SELECT blocked FROM claim WHERE id = NEW.claim_id) THEN RAISE EXCEPTION 'this claim has already been cleared'; END IF;
    NEW.supports := 'UNCHECKED';
  END IF;
  NEW.quote_matches := coalesce(CASE
    WHEN NEW.problem IS NOT NULL THEN false
    WHEN NEW.passage_id IS NOT NULL THEN quote_in(NEW.quote, (SELECT text FROM source_passage WHERE id = NEW.passage_id), 12)
    WHEN NEW.field_id IS NOT NULL THEN NEW.quote = (SELECT value FROM confirmed_fact WHERE field_id = NEW.field_id AND decision <> 'NOT_PRESENT')
    WHEN NEW.check_id IS NOT NULL THEN NEW.quote = (SELECT summary FROM check_result WHERE id = NEW.check_id)
    ELSE quote_in(NEW.quote, (SELECT text FROM text_span WHERE page_id = NEW.page_id AND span_key = NEW.span_key), 2) END, false);
  RETURN NEW;
END $$;
GRANT SELECT, INSERT ON argument_round, run_input, claim_answer, defence TO nyaya_app;
GRANT UPDATE (law) ON argument_round TO nyaya_app;
