-- Full-text search reads the newest rows first for common words (NewestFirstScan), so that it can
-- stop when the page is full.
CREATE INDEX IF NOT EXISTS prompt_ts_idx ON prompt (ts DESC NULLS LAST);
CREATE INDEX IF NOT EXISTS assistant_text_ts_idx ON assistant_text (ts DESC NULLS LAST);
CREATE INDEX IF NOT EXISTS bash_cmd_ts_idx ON bash_cmd (ts DESC NULLS LAST);
