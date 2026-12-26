-- Milestone 3: the law library, search, the citation gate and lawyer review.
CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE legal_source ADD COLUMN key text UNIQUE, ADD COLUMN aliases text[] NOT NULL DEFAULT '{}',
  ADD COLUMN in_force_from date, ADD COLUMN in_force_to date,   -- an Act's first and last day, or a judgment's date
  ADD COLUMN status text NOT NULL DEFAULT 'unverified' CHECK (status IN ('unverified','verified','disputed')),
  ADD COLUMN verified_by uuid REFERENCES app_user, ADD COLUMN verified_at timestamptz,
  ADD CHECK ((status = 'verified') = (verified_by IS NOT NULL AND verified_at IS NOT NULL));
ALTER TABLE source_passage ADD COLUMN heading text, ADD COLUMN page int, ADD COLUMN sort_no int NOT NULL DEFAULT 0;

-- Pieces of a passage, for search only. People read and quote the whole passage.
CREATE TABLE passage_chunk (
  passage_id uuid NOT NULL REFERENCES source_passage, chunk_no int NOT NULL, text text NOT NULL,
  embedding vector(384) NOT NULL, words tsvector NOT NULL, PRIMARY KEY (passage_id, chunk_no)
);
-- Word search that lets rare words count for more (BM25). Postgres' own ranking treats "court" and "compounding" alike.
CREATE TABLE chunk_word (word text NOT NULL, passage_id uuid NOT NULL, chunk_no int NOT NULL, score real NOT NULL, PRIMARY KEY (word, passage_id, chunk_no));
-- Called once a library is loaded. The score of a word in a piece never changes after that.
CREATE FUNCTION index_library_words() RETURNS void LANGUAGE sql AS $$
  TRUNCATE chunk_word;
  INSERT INTO chunk_word
  WITH w AS (SELECT c.passage_id, c.chunk_no, u.lexeme, cardinality(u.positions) AS tf FROM passage_chunk c, unnest(c.words) u),
  size AS (SELECT passage_id, chunk_no, sum(tf) AS n FROM w GROUP BY 1, 2), mean AS (SELECT avg(n) AS a, count(*) AS total FROM size), seen AS (SELECT lexeme, count(*) AS df FROM w GROUP BY 1)
  SELECT lexeme, passage_id, chunk_no, ln(1 + (total - df + 0.5) / (df + 0.5)) * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * n / a)) FROM w JOIN size USING (passage_id, chunk_no) JOIN seen USING (lexeme), mean $$;

-- ---- quotes ----
-- Letters and digits only, so line breaks, spacing and punctuation never decide whether a quote matches.
CREATE FUNCTION law_squash(t text) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
  SELECT regexp_replace(lower(normalize(t, NFKC)), '[^[:alnum:]]', '', 'g') $$;
-- Is the quote really in the text? "[...]" may stand for words left out; every part must then appear, in order.
CREATE FUNCTION quote_in(quote text, body text, shortest int) RETURNS boolean LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE part text; hay text := law_squash(body); at int; total int := 0;
BEGIN
  FOREACH part IN ARRAY regexp_split_to_array(quote, '\[?(\.\.\.|…)\]?') LOOP
    part := law_squash(part);
    CONTINUE WHEN part = '';
    IF length(part) < shortest THEN RETURN false; END IF;
    at := strpos(hay, part);
    IF at = 0 THEN RETURN false; END IF;
    hay := substr(hay, at + length(part));
    total := total + length(part);
  END LOOP;
  RETURN total > 0;
END $$;

-- ---- rules now point into the library ----
ALTER TABLE legal_rule ADD COLUMN quote text,                  -- the words relied on, when the passage is longer
  ADD COLUMN replaced_by uuid REFERENCES legal_rule;           -- a better source for the same law, not a change in the law
ALTER TABLE legal_rule DROP CONSTRAINT legal_rule_status_check, ADD CONSTRAINT legal_rule_status_check CHECK (status IN ('unverified','verified','disputed'));
ALTER TABLE holiday DROP CONSTRAINT holiday_status_check, ADD CONSTRAINT holiday_status_check CHECK (status IN ('unverified','verified','disputed')),
  ADD COLUMN id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE;
CREATE FUNCTION rule_quote_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.quote IS NOT NULL AND NOT quote_in(NEW.quote, (SELECT text FROM source_passage WHERE id = NEW.passage_id), 12) THEN
    RAISE EXCEPTION 'the quote for rule % is not in its passage', NEW.rule_key;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER rule_quote_guard BEFORE INSERT OR UPDATE OF quote, passage_id ON legal_rule FOR EACH ROW EXECUTE FUNCTION rule_quote_guard();

-- ---- the citation gate ----
-- The database works out quote_matches itself. Whatever a program sends is overwritten.
CREATE FUNCTION citation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NOT (SELECT blocked FROM claim WHERE id = NEW.claim_id) THEN RAISE EXCEPTION 'this claim has already been cleared'; END IF;
    NEW.supports := 'UNCHECKED';
  END IF;
  NEW.quote_matches := CASE WHEN NEW.passage_id IS NOT NULL THEN quote_in(NEW.quote, (SELECT text FROM source_passage WHERE id = NEW.passage_id), 12)
    ELSE quote_in(NEW.quote, (SELECT text FROM text_span WHERE page_id = NEW.page_id AND span_key = NEW.span_key), 2) END;
  RETURN NEW;
END $$;
CREATE TRIGGER citation_guard BEFORE INSERT OR UPDATE ON citation FOR EACH ROW EXECUTE FUNCTION citation_guard();
CREATE FUNCTION claim_cleared(c uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
  SELECT count(*) > 0 AND bool_and(quote_matches AND supports IN ('YES','RESOLVED_BY_PERSON')) FROM citation WHERE claim_id = c $$;
CREATE FUNCTION claim_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT NEW.blocked AND NOT claim_cleared(NEW.id) THEN RAISE EXCEPTION 'a claim stays blocked until every citation is found, quoted correctly and supports it'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER claim_guard BEFORE INSERT OR UPDATE ON claim FOR EACH ROW EXECUTE FUNCTION claim_guard();
CREATE FUNCTION citation_changed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE claim SET blocked = true WHERE id = NEW.claim_id AND NOT blocked AND NOT claim_cleared(id);
  RETURN NULL;
END $$;
CREATE TRIGGER citation_changed AFTER UPDATE ON citation FOR EACH ROW EXECUTE FUNCTION citation_changed();

-- ---- lawyer review ----
CREATE TABLE law_review (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  kind text NOT NULL CHECK (kind IN ('RULE','HOLIDAY','SOURCE')), target_id uuid NOT NULL,
  decision text NOT NULL CHECK (decision IN ('CONFIRMED','PROBLEM')), note text,
  reviewer uuid NOT NULL REFERENCES app_user, at timestamptz NOT NULL DEFAULT now(),
  reviewed_tx xid8 NOT NULL DEFAULT pg_current_xact_id() CONSTRAINT one_review_at_a_time UNIQUE,
  CHECK (decision = 'CONFIRMED' OR length(trim(coalesce(note, ''))) > 0)
);
-- Runs as the owner, so a review is the only way the app can change a status.
CREATE FUNCTION law_review_guard() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
DECLARE s text := CASE NEW.decision WHEN 'CONFIRMED' THEN 'verified' ELSE 'disputed' END; who uuid := CASE NEW.decision WHEN 'CONFIRMED' THEN NEW.reviewer END; n int;
BEGIN
  NEW.reviewed_tx := pg_current_xact_id(); NEW.at := now();
  IF NOT EXISTS (SELECT FROM app_user WHERE id = NEW.reviewer AND role = 'LAWYER' AND active) THEN RAISE EXCEPTION 'only a lawyer can review the law'; END IF;
  IF NEW.kind = 'RULE' THEN UPDATE legal_rule SET status = s, verified_by = who, verified_at = CASE WHEN who IS NOT NULL THEN now() END WHERE id = NEW.target_id AND replaced_by IS NULL;
  ELSIF NEW.kind = 'HOLIDAY' THEN UPDATE holiday SET status = s, verified_by = who, verified_at = CASE WHEN who IS NOT NULL THEN now() END WHERE id = NEW.target_id;
  ELSE UPDATE legal_source SET status = s, verified_by = who, verified_at = CASE WHEN who IS NOT NULL THEN now() END WHERE id = NEW.target_id; END IF;
  GET DIAGNOSTICS n = ROW_COUNT;
  IF n <> 1 THEN RAISE EXCEPTION 'nothing to review with that id'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER law_review_guard BEFORE INSERT ON law_review FOR EACH ROW EXECUTE FUNCTION law_review_guard();
CREATE TRIGGER law_review_frozen BEFORE UPDATE OR DELETE ON law_review FOR EACH ROW EXECUTE FUNCTION refuse_change();

ALTER TABLE check_run ADD COLUMN applicable jsonb;             -- which procedure and evidence law governs, with steps
REVOKE UPDATE ON legal_rule FROM nyaya_app;
REVOKE UPDATE (status, verified_by, verified_at) ON legal_rule FROM nyaya_app;
GRANT SELECT ON passage_chunk, chunk_word TO nyaya_app;
GRANT SELECT, INSERT ON law_review TO nyaya_app;
