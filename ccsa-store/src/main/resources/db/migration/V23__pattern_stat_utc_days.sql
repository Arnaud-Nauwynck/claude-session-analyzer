-- Days of the pattern statistics were those of the writer's time zone; they are UTC days now.
-- Recompute every row (the same aggregation as PatternStore).
DELETE FROM pattern_stat_day;
INSERT INTO pattern_stat_day (pattern_id, project_id, "day", calls, errors, p50, p95, bytes)
SELECT m.pattern_id, s.project_id, CAST(t.ts AT TIME ZONE 'UTC' AS DATE), COUNT(*),
  SUM(CASE WHEN t.is_error THEN 1 ELSE 0 END),
  PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY t.latency_ms),
  PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY t.latency_ms),
  SUM(t.result_bytes)
FROM tool_call t JOIN tool_call_match m ON m.tool_call_id = t.id
  JOIN session s ON s.session_id = t.session_id
WHERE t.ts IS NOT NULL
GROUP BY m.pattern_id, s.project_id, CAST(t.ts AT TIME ZONE 'UTC' AS DATE);
