-- The foreign key on tool_call_match.pattern_id already has its own index. A second one on the
-- same column only slows down every ingest and re-match write.
DROP INDEX IF EXISTS tool_call_match_pattern_idx;
