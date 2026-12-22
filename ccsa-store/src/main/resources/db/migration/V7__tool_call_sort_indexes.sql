-- E03 grid sorts. The translator orders by the sorted column, then by id, and pages with
-- OFFSET. Without an index on the sort column every page sorted the whole table (1M calls: 1-30 s,
-- and the sort by latency timed out). With these indexes H2 reads the first rows of the index in
-- order, so a sorted page costs about as much as the offset it skips. Ids are never null, and
-- nulls sort last in the translator's DESC order, which is H2's default for DESC.
CREATE INDEX IF NOT EXISTS tool_call_ts_id_idx ON tool_call (ts DESC, id ASC);
CREATE INDEX IF NOT EXISTS tool_call_latency_idx ON tool_call (latency_ms DESC, id ASC);
CREATE INDEX IF NOT EXISTS tool_call_bytes_idx ON tool_call (result_bytes DESC, id ASC);
