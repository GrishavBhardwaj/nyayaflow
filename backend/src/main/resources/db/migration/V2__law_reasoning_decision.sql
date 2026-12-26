-- Tables for Milestones 2-6. Created now so the rules that protect the judge's decision are in place from the start.
CREATE TABLE party (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file,
  side text NOT NULL CHECK (side IN ('COMPLAINANT','ACCUSED')),
  kind text NOT NULL CHECK (kind IN ('INDIVIDUAL','COMPANY','FIRM','OTHER')), name text NOT NULL,
  source_field uuid REFERENCES extracted_field
);
CREATE TABLE cheque (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file,
  number text NOT NULL, amount numeric(15,2) NOT NULL CHECK (amount > 0), UNIQUE (case_id, number)
);
CREATE TABLE case_event (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file,
  cheque_id uuid REFERENCES cheque, kind text NOT NULL, event_date date NOT NULL,
  source_field uuid NOT NULL REFERENCES extracted_field
);

CREATE TABLE legal_source (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), kind text NOT NULL CHECK (kind IN ('STATUTE','JUDGMENT','RULES','CALENDAR')),
  title text NOT NULL, citation text NOT NULL, url text NOT NULL, retrieved_on date NOT NULL, sha256 text NOT NULL
);
CREATE TABLE source_passage (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), source_id uuid NOT NULL REFERENCES legal_source,
  locator text NOT NULL, text text NOT NULL, UNIQUE (source_id, locator)
);
CREATE TABLE legal_rule (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), rule_key text NOT NULL, version int NOT NULL, value jsonb NOT NULL,
  effective_from date NOT NULL, effective_to date, passage_id uuid NOT NULL REFERENCES source_passage,
  status text NOT NULL DEFAULT 'unverified' CHECK (status IN ('unverified','verified')),
  verified_by uuid REFERENCES app_user, verified_at timestamptz, UNIQUE (rule_key, version),
  CHECK (effective_to IS NULL OR effective_to >= effective_from),
  CHECK ((status = 'verified') = (verified_by IS NOT NULL AND verified_at IS NOT NULL))
);
CREATE TABLE holiday (
  court_id text NOT NULL REFERENCES court, day date NOT NULL, name text NOT NULL,
  source_id uuid NOT NULL REFERENCES legal_source, PRIMARY KEY (court_id, day)
);

CREATE TABLE check_result (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file, cheque_id uuid REFERENCES cheque,
  check_key text NOT NULL, version int NOT NULL, outcome text NOT NULL CHECK (outcome IN ('PASS','FAIL','UNCLEAR')), summary text NOT NULL
);
CREATE TABLE date_step (
  check_id uuid NOT NULL REFERENCES check_result, step_no int NOT NULL, description text NOT NULL, result_date date,
  rule_id uuid REFERENCES legal_rule, source_field uuid REFERENCES extracted_field, PRIMARY KEY (check_id, step_no)
);

CREATE TABLE issue (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file,
  issue_no int NOT NULL, question text NOT NULL, UNIQUE (case_id, issue_no)
);
CREATE TABLE argument (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), issue_id uuid NOT NULL REFERENCES issue, agent_run_id uuid NOT NULL REFERENCES agent_run,
  side text NOT NULL CHECK (side IN ('COMPLAINANT','ACCUSED')), is_rebuttal boolean NOT NULL DEFAULT false, text text NOT NULL
);
CREATE TABLE analysis (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), issue_id uuid NOT NULL REFERENCES issue, agent_run_id uuid NOT NULL REFERENCES agent_run,
  content jsonb NOT NULL
);
CREATE TABLE claim (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), argument_id uuid REFERENCES argument, analysis_id uuid REFERENCES analysis,
  text text NOT NULL, blocked boolean NOT NULL DEFAULT true, CHECK (num_nonnulls(argument_id, analysis_id) = 1)
);
CREATE TABLE citation (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), claim_id uuid NOT NULL REFERENCES claim,
  page_id uuid, span_key text, passage_id uuid REFERENCES source_passage, quote text NOT NULL,
  quote_matches boolean NOT NULL DEFAULT false, supports text NOT NULL DEFAULT 'UNCHECKED' CHECK (supports IN ('UNCHECKED','YES','NO','RESOLVED_BY_PERSON')),
  FOREIGN KEY (page_id, span_key) REFERENCES text_span, CHECK (num_nonnulls(span_key, passage_id) = 1), CHECK ((page_id IS NULL) = (span_key IS NULL))
);
CREATE TABLE critic_note (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file, claim_id uuid REFERENCES claim,
  agent_run_id uuid NOT NULL REFERENCES agent_run, kind text NOT NULL, text text NOT NULL
);

CREATE TABLE finding (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), issue_id uuid NOT NULL REFERENCES issue, version int NOT NULL,
  response text NOT NULL CHECK (response IN ('AGREE','DISAGREE','EDIT')),
  finding text NOT NULL CHECK (length(trim(finding)) > 0), reason text NOT NULL CHECK (length(trim(reason)) > 0),
  judge_id uuid NOT NULL REFERENCES app_user, recorded_at timestamptz NOT NULL DEFAULT now(),
  recorded_tx xid8 NOT NULL DEFAULT pg_current_xact_id() CONSTRAINT one_finding_at_a_time UNIQUE,
  UNIQUE (issue_id, version)
);
CREATE FUNCTION finding_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.recorded_tx := pg_current_xact_id();
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.judge_id AND role = 'JUDGE' AND active) THEN
    RAISE EXCEPTION 'only a judge can record a finding';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER finding_guard BEFORE INSERT ON finding FOR EACH ROW EXECUTE FUNCTION finding_guard();
CREATE TRIGGER finding_frozen BEFORE UPDATE OR DELETE ON finding FOR EACH ROW EXECUTE FUNCTION refuse_change();

CREATE TABLE draft_order (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file, version int NOT NULL,
  body jsonb NOT NULL, findings_text jsonb, order_text jsonb,
  label text NOT NULL DEFAULT 'AI-assisted draft. Not a judgment.' CHECK (label = 'AI-assisted draft. Not a judgment.'),
  created_at timestamptz NOT NULL DEFAULT now(), UNIQUE (case_id, version)
);
CREATE FUNCTION draft_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.findings_text IS NOT NULL OR NEW.order_text IS NOT NULL) AND (
       NOT EXISTS (SELECT FROM issue WHERE case_id = NEW.case_id)
       OR EXISTS (SELECT FROM issue i WHERE i.case_id = NEW.case_id AND NOT EXISTS (SELECT FROM finding f WHERE f.issue_id = i.id))) THEN
    RAISE EXCEPTION 'the judge must record a finding on every issue first';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER draft_guard BEFORE INSERT ON draft_order FOR EACH ROW EXECUTE FUNCTION draft_guard();
CREATE TRIGGER draft_frozen BEFORE UPDATE OR DELETE ON draft_order FOR EACH ROW EXECUTE FUNCTION refuse_change();

CREATE TABLE case_action (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), case_id uuid NOT NULL REFERENCES case_file,
  action text NOT NULL CHECK (action IN ('ACCEPT','FRESH_EVALUATION','HUMAN_HEARING','MORE_EVIDENCE','REOPEN')),
  instructions text, judge_id uuid NOT NULL REFERENCES app_user, at timestamptz NOT NULL DEFAULT now()
);
GRANT SELECT, INSERT ON party, cheque, case_event, legal_source, source_passage, legal_rule, holiday, check_result, date_step,
  issue, argument, analysis, claim, citation, critic_note, finding, draft_order, case_action TO nyaya_app;
GRANT UPDATE (status, verified_by, verified_at) ON legal_rule TO nyaya_app;
GRANT UPDATE (blocked) ON claim TO nyaya_app;
GRANT UPDATE (quote_matches, supports) ON citation TO nyaya_app;
