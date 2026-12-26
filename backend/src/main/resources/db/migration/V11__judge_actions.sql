-- Milestone 6: what the judge does with a case, the sentence, and fresh evaluations. Everything is kept; nothing is overwritten.

-- What a judge asked the agents to look at in a fresh evaluation. Both teams get the same words.
ALTER TABLE argument_round ADD COLUMN asked_for text;

-- The judge's own sentence. The AI only lists options.
CREATE TABLE sentence (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), decision_id uuid NOT NULL REFERENCES case_decision, version int NOT NULL,
  months int NOT NULL DEFAULT 0 CHECK (months >= 0), fine numeric(15,2) NOT NULL DEFAULT 0 CHECK (fine >= 0), compensation numeric(15,2) NOT NULL DEFAULT 0 CHECK (compensation >= 0),
  terms text, reason text NOT NULL CHECK (length(trim(reason)) > 0),
  judge_id uuid NOT NULL REFERENCES app_user, recorded_at timestamptz NOT NULL DEFAULT now(), UNIQUE (decision_id, version),
  CHECK (months > 0 OR fine > 0 OR compensation > 0 OR length(trim(coalesce(terms, ''))) > 0)
);
CREATE FUNCTION sentence_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.judge_id AND role = 'JUDGE' AND active) THEN RAISE EXCEPTION 'only a judge can pass sentence'; END IF;
  IF NOT decision_stands(NEW.decision_id) OR (SELECT outcome FROM case_decision WHERE id = NEW.decision_id) <> 'CONVICT' THEN RAISE EXCEPTION 'a sentence needs a standing conviction'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER sentence_guard BEFORE INSERT ON sentence FOR EACH ROW EXECUTE FUNCTION sentence_guard();
CREATE TRIGGER sentence_frozen BEFORE UPDATE OR DELETE ON sentence FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- ---- case actions ----
ALTER TABLE case_action ADD COLUMN version int NOT NULL DEFAULT 0, ADD COLUMN round_id uuid REFERENCES argument_round,
  ADD COLUMN draft_version int, ADD COLUMN draft_sha256 text,
  ADD COLUMN acted_tx xid8 NOT NULL DEFAULT pg_current_xact_id() CONSTRAINT one_action_at_a_time UNIQUE,
  ADD CONSTRAINT action_version UNIQUE (case_id, version),
  ADD CHECK (action = 'ACCEPT' OR length(trim(coalesce(instructions, ''))) > 0),
  ADD CHECK ((action = 'ACCEPT') = (draft_version IS NOT NULL)), ADD CHECK ((action = 'ACCEPT') = (draft_sha256 IS NOT NULL));
-- A fresh evaluation leaves the case open, so it does not count here.
CREATE FUNCTION case_state(c uuid) RETURNS text LANGUAGE sql STABLE AS $$
  SELECT coalesce((SELECT CASE action WHEN 'ACCEPT' THEN 'ACCEPTED' WHEN 'HUMAN_HEARING' THEN 'HEARING' WHEN 'MORE_EVIDENCE' THEN 'EVIDENCE' ELSE 'OPEN' END
    FROM case_action WHERE case_id = c AND action <> 'FRESH_EVALUATION' ORDER BY version DESC LIMIT 1), 'OPEN') $$;
-- The same lock the app takes, so an acceptance and a late change can never slip past each other.
CREATE FUNCTION lock_case(c uuid) RETURNS void LANGUAGE sql AS $$ SELECT pg_advisory_xact_lock(hashtextextended(c::text, 4)) $$;

CREATE FUNCTION action_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE d draft_order; o case_decision; now_state text;
BEGIN
  PERFORM lock_case(NEW.case_id);
  now_state := case_state(NEW.case_id);
  NEW.acted_tx := pg_current_xact_id();
  NEW.version := (SELECT coalesce(max(version), 0) + 1 FROM case_action WHERE case_id = NEW.case_id);
  NEW.round_id := newest_round(NEW.case_id);
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.judge_id AND role = 'JUDGE' AND active) THEN RAISE EXCEPTION 'only a judge can act on a case'; END IF;
  IF (NEW.action = 'REOPEN') = (now_state = 'OPEN') THEN RAISE EXCEPTION 'this case is %', lower(now_state); END IF;
  IF NEW.action = 'ACCEPT' THEN
    SELECT * INTO d FROM draft_order WHERE case_id = NEW.case_id ORDER BY version DESC LIMIT 1;
    IF d.version IS DISTINCT FROM NEW.draft_version THEN RAISE EXCEPTION 'only the newest draft can be accepted'; END IF;
    IF d.order_text IS NULL OR d.findings_text IS NULL OR d.round_id IS DISTINCT FROM newest_round(NEW.case_id) OR NOT decision_stands(d.decision_id) THEN RAISE EXCEPTION 'this draft is not complete'; END IF;
    SELECT * INTO o FROM case_decision WHERE id = d.decision_id;
    IF o.outcome = 'CONVICT' AND (d.order_text->'passed'->>'id')::uuid IS DISTINCT FROM (SELECT id FROM sentence WHERE decision_id = o.id ORDER BY version DESC LIMIT 1)
       OR o.outcome = 'CONVICT' AND d.order_text->'passed' IS NULL THEN RAISE EXCEPTION 'a conviction needs the judge''s sentence first'; END IF;
    NEW.draft_sha256 := encode(sha256(convert_to(d.body::text || d.findings_text::text || d.order_text::text, 'UTF8')), 'hex');
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER action_guard BEFORE INSERT ON case_action FOR EACH ROW EXECUTE FUNCTION action_guard();
CREATE TRIGGER action_frozen BEFORE UPDATE OR DELETE ON case_action FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- Once accepted, nothing about a case changes until the judge reopens it. While a hearing or evidence is awaited, papers may
-- still come in, but findings, decisions and new rounds wait.
CREATE FUNCTION case_must_be_open() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE c uuid; s text; r jsonb := to_jsonb(NEW);
BEGIN
  c := CASE TG_TABLE_NAME
    WHEN 'finding' THEN (SELECT case_id FROM issue WHERE id = (r->>'issue_id')::uuid)
    WHEN 'case_decision' THEN (SELECT case_id FROM argument_round WHERE id = (r->>'round_id')::uuid)
    WHEN 'sentence' THEN (SELECT a.case_id FROM case_decision d JOIN argument_round a ON a.id = d.round_id WHERE d.id = (r->>'decision_id')::uuid)
    WHEN 'support_resolution' THEN (SELECT i.case_id FROM claim k LEFT JOIN argument a ON a.id = k.argument_id LEFT JOIN analysis n ON n.id = k.analysis_id LEFT JOIN order_part o ON o.id = k.order_part_id
        LEFT JOIN agent_run g ON g.id = o.agent_run_id JOIN LATERAL (SELECT case_id FROM issue WHERE id = coalesce(a.issue_id, n.issue_id) UNION ALL SELECT g.case_id WHERE g.id IS NOT NULL LIMIT 1) i ON true WHERE k.id = (r->>'claim_id')::uuid)
    WHEN 'field_confirmation' THEN (SELECT d.case_id FROM extracted_field f JOIN document d ON d.id = f.document_id WHERE f.id = (r->>'field_id')::uuid)
    ELSE (r->>'case_id')::uuid END;
  PERFORM lock_case(c);
  s := case_state(c);
  IF s = 'ACCEPTED' THEN RAISE EXCEPTION 'the judge has accepted this case, so it must be reopened first'; END IF;
  IF s <> 'OPEN' AND TG_ARGV[0] = 'open' THEN RAISE EXCEPTION 'this case is waiting for a hearing or evidence'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER case_open BEFORE INSERT ON finding FOR EACH ROW EXECUTE FUNCTION case_must_be_open('open');
CREATE TRIGGER case_open BEFORE INSERT ON case_decision FOR EACH ROW EXECUTE FUNCTION case_must_be_open('open');
CREATE TRIGGER case_open BEFORE INSERT ON sentence FOR EACH ROW EXECUTE FUNCTION case_must_be_open('open');
CREATE TRIGGER case_open BEFORE INSERT ON support_resolution FOR EACH ROW EXECUTE FUNCTION case_must_be_open('open');
CREATE TRIGGER case_open BEFORE INSERT ON argument_round FOR EACH ROW EXECUTE FUNCTION case_must_be_open('open');
CREATE TRIGGER case_open BEFORE INSERT ON draft_order FOR EACH ROW EXECUTE FUNCTION case_must_be_open('not accepted');
CREATE TRIGGER case_open BEFORE INSERT ON check_run FOR EACH ROW EXECUTE FUNCTION case_must_be_open('not accepted');
CREATE TRIGGER case_open BEFORE INSERT ON document FOR EACH ROW EXECUTE FUNCTION case_must_be_open('not accepted');
CREATE TRIGGER case_open BEFORE INSERT ON field_confirmation FOR EACH ROW EXECUTE FUNCTION case_must_be_open('not accepted');
GRANT SELECT, INSERT ON sentence TO nyaya_app;
