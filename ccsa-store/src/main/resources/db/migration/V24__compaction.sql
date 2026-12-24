-- E12: the columns of CompactionRow. The table of V1 was never filled.
ALTER TABLE compaction ADD COLUMN IF NOT EXISTS agent_id VARCHAR(128);
ALTER TABLE compaction ADD COLUMN IF NOT EXISTS compact_trigger VARCHAR(32);
ALTER TABLE compaction ADD COLUMN IF NOT EXISTS pre_tokens BIGINT;
ALTER TABLE compaction ADD COLUMN IF NOT EXISTS post_tokens BIGINT;
ALTER TABLE compaction ADD COLUMN IF NOT EXISTS summary_text CLOB;
ALTER TABLE compaction DROP COLUMN IF EXISTS summary;
CREATE INDEX IF NOT EXISTS ix_compaction_session ON compaction (session_id);
