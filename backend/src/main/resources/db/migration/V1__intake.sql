DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'nyaya_app') THEN CREATE ROLE nyaya_app LOGIN; END IF;
END $$;
ALTER ROLE nyaya_app PASSWORD '${appPassword}';

CREATE TABLE court (
  id text PRIMARY KEY, name text NOT NULL, state text NOT NULL, high_court text NOT NULL,
  ai_view_visible boolean NOT NULL DEFAULT true
);
INSERT INTO court VALUES
  ('DELHI', 'Delhi District Courts', 'Delhi', 'High Court of Delhi', true),
  ('GURUGRAM', 'District Court, Gurugram', 'Haryana', 'High Court of Punjab and Haryana', true);

CREATE TABLE app_user (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  username text NOT NULL UNIQUE, display_name text NOT NULL, password_hash text NOT NULL,
  role text NOT NULL CHECK (role IN ('CLERK','JUDGE','LAWYER','ADMIN')),
  active boolean NOT NULL DEFAULT true
);

CREATE TABLE case_file (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  reference text NOT NULL UNIQUE CHECK (reference ~ '^[A-Z0-9][A-Z0-9-]{2,39}$'),
  title text NOT NULL, court_id text NOT NULL REFERENCES court,
  -- MVP guardrail: real cases are refused by the database itself.
  synthetic boolean NOT NULL CONSTRAINT synthetic_cases_only CHECK (synthetic),
  created_by uuid NOT NULL REFERENCES app_user, created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE document (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  case_id uuid NOT NULL REFERENCES case_file,
  doc_type text NOT NULL, original_name text NOT NULL, media_type text NOT NULL,
  sha256 text NOT NULL, size_bytes bigint NOT NULL, page_count int NOT NULL DEFAULT 0,
  status text NOT NULL CHECK (status IN ('UPLOADED','OCR_DONE','OCR_FAILED','AI_PREPARED','AI_REJECTED','TO_CONFIRM','CONFIRMED')),
  status_detail text,
  uploaded_by uuid NOT NULL REFERENCES app_user, uploaded_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (case_id, sha256)
);

CREATE TABLE page (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  document_id uuid NOT NULL REFERENCES document,
  page_no int NOT NULL CHECK (page_no > 0), width int NOT NULL, height int NOT NULL,
  UNIQUE (document_id, page_no)
);

-- One OCR line. words = [{"t":text,"b":[x0,y0,x1,y1]}] with positions as fractions of the page.
CREATE TABLE text_span (
  page_id uuid NOT NULL REFERENCES page, span_key text NOT NULL, line_no int NOT NULL,
  text text NOT NULL, words jsonb NOT NULL, translation text,
  PRIMARY KEY (page_id, span_key)
);

CREATE TABLE agent_run (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  case_id uuid NOT NULL REFERENCES case_file, document_id uuid REFERENCES document,
  agent text NOT NULL, provider text NOT NULL, requested_model text NOT NULL,
  prompt_sha256 text NOT NULL, input_sha256 text NOT NULL, job_folder text NOT NULL,
  status text NOT NULL CHECK (status IN ('PREPARED','IMPORTED','REJECTED','CANCELLED')),
  output jsonb, output_sha256 text, files_opened text, error text,
  created_by uuid NOT NULL REFERENCES app_user,
  created_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz
);
CREATE UNIQUE INDEX one_open_run_per_document ON agent_run (document_id, agent) WHERE status = 'PREPARED';

-- What the AI read. Never edited; people record their decision in field_confirmation.
CREATE TABLE extracted_field (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  document_id uuid NOT NULL REFERENCES document, agent_run_id uuid NOT NULL REFERENCES agent_run,
  field_key text NOT NULL, item int NOT NULL DEFAULT 1, sort_no int NOT NULL,
  label text NOT NULL, data_type text NOT NULL CHECK (data_type IN ('TEXT','DATE','AMOUNT','INTEGER')),
  value text, verbatim text, translation text, page_no int, box jsonb,
  location_source text NOT NULL CHECK (location_source IN ('OCR','AI_ESTIMATE','NONE')),
  text_check text NOT NULL CHECK (text_check IN ('MATCH','PARTIAL','MISMATCH','NOT_CHECKED')),
  value_check text NOT NULL CHECK (value_check IN ('MATCH','MISMATCH','NOT_CHECKED')),
  note text,
  UNIQUE (agent_run_id, field_key, item)
);

CREATE TABLE field_confirmation (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  field_id uuid NOT NULL REFERENCES extracted_field, version int NOT NULL,
  decision text NOT NULL CHECK (decision IN ('CONFIRMED','CORRECTED','NOT_PRESENT')),
  value text, page_no int, box jsonb,
  confirmed_by uuid NOT NULL REFERENCES app_user, confirmed_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (field_id, version),
  CONSTRAINT confirmed_values_need_a_place CHECK (
    (decision = 'NOT_PRESENT' AND value IS NULL AND page_no IS NULL AND box IS NULL)
    OR (decision <> 'NOT_PRESENT' AND value IS NOT NULL AND page_no IS NOT NULL AND box IS NOT NULL))
);

-- The only view later steps may read facts from.
CREATE VIEW confirmed_fact AS
SELECT DISTINCT ON (f.id) d.case_id, f.document_id, d.doc_type, f.id AS field_id, f.field_key, f.item, f.data_type,
       c.decision, c.value, c.page_no, c.box, c.version, c.confirmed_by, c.confirmed_at
FROM extracted_field f JOIN document d ON d.id = f.document_id JOIN field_confirmation c ON c.field_id = f.id
ORDER BY f.id, c.version DESC;

CREATE TABLE audit_log (
  id bigint PRIMARY KEY, at timestamptz NOT NULL, actor text NOT NULL, action text NOT NULL,
  entity text NOT NULL, entity_id text NOT NULL, detail jsonb NOT NULL, prev_hash text NOT NULL, hash text NOT NULL
);
CREATE FUNCTION audit_hash(a audit_log) RETURNS text LANGUAGE sql STABLE AS $$
  SELECT encode(sha256(convert_to(jsonb_build_array(a.id, extract(epoch FROM a.at), a.actor, a.action, a.entity,
    a.entity_id, a.detail, a.prev_hash)::text, 'UTF8')), 'hex')
$$;
CREATE FUNCTION audit_append() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE last audit_log;
BEGIN
  PERFORM pg_advisory_xact_lock(138);
  SELECT * INTO last FROM audit_log ORDER BY id DESC LIMIT 1;
  NEW.id := coalesce(last.id, 0) + 1;
  NEW.at := clock_timestamp();
  NEW.prev_hash := coalesce(last.hash, repeat('0', 64));
  NEW.hash := audit_hash(NEW);
  RETURN NEW;
END $$;
CREATE TRIGGER audit_append BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION audit_append();
CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION '% is append-only', TG_TABLE_NAME; END $$;
CREATE TRIGGER audit_frozen BEFORE UPDATE OR DELETE ON audit_log FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER audit_no_truncate BEFORE TRUNCATE ON audit_log EXECUTE FUNCTION refuse_change();
CREATE TRIGGER confirmation_frozen BEFORE UPDATE OR DELETE ON field_confirmation FOR EACH ROW EXECUTE FUNCTION refuse_change();
CREATE TRIGGER extraction_frozen BEFORE UPDATE OR DELETE ON extracted_field FOR EACH ROW EXECUTE FUNCTION refuse_change();
-- Returns the first entry whose content or link to the previous entry no longer adds up.
CREATE FUNCTION audit_first_broken() RETURNS bigint LANGUAGE sql STABLE AS $$
  SELECT min(id) FROM (
    SELECT a.id, a.hash = audit_hash(a) AS own_ok,
           a.prev_hash = coalesce(lag(a.hash) OVER (ORDER BY a.id), repeat('0', 64)) AS link_ok,
           a.id = row_number() OVER (ORDER BY a.id) AS seq_ok
    FROM audit_log a) t WHERE NOT (own_ok AND link_ok AND seq_ok)
$$;

-- db-scheduler's own table
CREATE TABLE scheduled_tasks (
  task_name text NOT NULL, task_instance text NOT NULL, task_data bytea, execution_time timestamptz NOT NULL,
  picked boolean NOT NULL, picked_by text, last_success timestamptz, last_failure timestamptz,
  consecutive_failures int, last_heartbeat timestamptz, version bigint NOT NULL, priority smallint,
  PRIMARY KEY (task_name, task_instance)
);
CREATE INDEX execution_time_idx ON scheduled_tasks (execution_time);
CREATE INDEX last_heartbeat_idx ON scheduled_tasks (last_heartbeat);

GRANT SELECT ON court, app_user, confirmed_fact TO nyaya_app;
GRANT INSERT, UPDATE ON app_user TO nyaya_app;
GRANT SELECT, INSERT ON case_file, page, text_span, extracted_field, field_confirmation, audit_log TO nyaya_app;
GRANT SELECT, INSERT, UPDATE ON document, agent_run TO nyaya_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON scheduled_tasks TO nyaya_app;
