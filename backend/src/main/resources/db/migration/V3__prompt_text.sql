-- The full wording behind each agent_run.prompt_sha256, so the audit trail stays readable after a prompt changes.
CREATE TABLE prompt_version (sha256 text PRIMARY KEY, content text NOT NULL, first_used timestamptz NOT NULL DEFAULT now());
CREATE TRIGGER prompt_frozen BEFORE UPDATE OR DELETE ON prompt_version FOR EACH ROW EXECUTE FUNCTION refuse_change();
GRANT SELECT, INSERT ON prompt_version TO nyaya_app;
