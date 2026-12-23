-- The version of the extractors that wrote a session. An older one makes the next index read the
-- session again, so new columns and fixes reach unchanged sessions without --rebuild.
ALTER TABLE session ADD COLUMN IF NOT EXISTS extractor_version INTEGER NOT NULL DEFAULT 0;
