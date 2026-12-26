-- The rules engine. Confirmed facts go in; every check keeps its readings and every counting step.
-- `cheque` and `case_event` would have been second copies of confirmed_fact, so they go. Nothing ever wrote to them.
DO $$ BEGIN
  IF EXISTS (SELECT FROM cheque) OR EXISTS (SELECT FROM case_event) OR EXISTS (SELECT FROM check_result) OR EXISTS (SELECT FROM date_step) THEN
    RAISE EXCEPTION 'expected these tables to be empty';
  END IF;
END $$;
DROP TABLE date_step, check_result, case_event, cheque;

CREATE TABLE check_run (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file, version int NOT NULL,
  inputs_sha256 text NOT NULL,   -- the exact facts, rules and holidays used
  settlement jsonb, run_by uuid NOT NULL REFERENCES app_user, run_at timestamptz NOT NULL DEFAULT now(), UNIQUE (case_id, version)
);
CREATE TABLE check_result (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), run_id uuid NOT NULL REFERENCES check_run, sort_no int NOT NULL,
  check_key text NOT NULL, cheque_no text, title text NOT NULL,
  outcome text NOT NULL CHECK (outcome IN ('PASS','FAIL','UNCLEAR')), summary text NOT NULL, UNIQUE (run_id, sort_no)
);
-- One row per counting step. A check with two possible readings of the law or the papers has two reading_no values.
CREATE TABLE check_step (
  check_id uuid NOT NULL REFERENCES check_result, reading_no int NOT NULL, step_no int NOT NULL,
  reading_label text NOT NULL, reading_outcome text NOT NULL CHECK (reading_outcome IN ('PASS','FAIL','UNCLEAR')),
  description text NOT NULL, result_date date, rule_id uuid REFERENCES legal_rule, source_field uuid REFERENCES extracted_field,
  PRIMARY KEY (check_id, reading_no, step_no)
);
CREATE TRIGGER check_run_frozen BEFORE UPDATE OR DELETE ON check_run FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER check_result_frozen BEFORE UPDATE OR DELETE ON check_result FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER check_step_frozen BEFORE UPDATE OR DELETE ON check_step FOR EACH ROW EXECUTE FUNCTION refuse_change();
GRANT SELECT, INSERT ON check_run, check_result, check_step TO nyaya_app;

ALTER TABLE legal_source ADD COLUMN sha256_of text NOT NULL DEFAULT 'FILE' CHECK (sha256_of IN ('FILE','PASSAGES'));
ALTER TABLE legal_rule ADD COLUMN title text NOT NULL, ADD COLUMN note text;
-- open = true records a day the court sat although its weekday is normally a holiday.
ALTER TABLE holiday ADD COLUMN open boolean NOT NULL DEFAULT false,
  ADD COLUMN status text NOT NULL DEFAULT 'unverified' CHECK (status IN ('unverified','verified')),
  ADD COLUMN verified_by uuid REFERENCES app_user, ADD COLUMN verified_at timestamptz,
  ADD CHECK ((status = 'verified') = (verified_by IS NOT NULL AND verified_at IS NOT NULL));

-- Law is loaded by reviewed migrations only. The app may read it, and later record a lawyer's verification.
REVOKE INSERT ON legal_source, source_passage, legal_rule, holiday FROM nyaya_app;
