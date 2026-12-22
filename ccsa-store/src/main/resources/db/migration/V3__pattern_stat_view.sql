-- E17 pattern statistics over all stored calls: tool_call joined to tool_call_match.
-- A call matched by several patterns (ALL mode) counts once for each of them.
-- Latency percentiles are over latency_ms; output bytes over result_bytes.
-- attributed_tokens_estimate is an ESTIMATE: the output tokens of the assistant message carrying a
-- call, split evenly over the tool calls of that message.
-- retries: calls of a pattern where one of the 3 previous calls of the same session and agent was
-- a failed call of the same pattern.

-- The position of every call in its session and agent, with its token share.
CREATE OR REPLACE VIEW tool_call_sequence AS
SELECT
  t.id         AS tool_call_id,
  t.session_id AS session_id,
  t.agent_id   AS agent_id,
  ROW_NUMBER() OVER (PARTITION BY t.session_id, t.agent_id ORDER BY t.ts, t.id) AS seq,
  CAST(a.output_tokens AS DOUBLE PRECISION)
    / COUNT(*) OVER (PARTITION BY t.session_id, t.assistant_message_id)          AS token_share
FROM tool_call t
LEFT JOIN (
  SELECT session_id, message_id, MAX(output_tokens) AS output_tokens
  FROM assistant_turn
  GROUP BY session_id, message_id
) a ON a.session_id = t.session_id AND a.message_id = t.assistant_message_id;

CREATE OR REPLACE VIEW pattern_stat AS
SELECT
  x.pattern_id                                   AS pattern_id,
  p.name                                         AS pattern_name,
  COUNT(*)                                       AS calls,
  COUNT(DISTINCT x.session_id)                   AS sessions,
  SUM(CASE WHEN x.is_error THEN 1 ELSE 0 END)    AS errors,
  SUM(CASE WHEN x.is_error THEN 1 ELSE 0 END) * 1.0 / COUNT(*)                AS error_rate,
  SUM(CASE WHEN x.status = 'INTERRUPTED' THEN 1 ELSE 0 END)                   AS interrupted,
  PERCENTILE_CONT(0.5)  WITHIN GROUP (ORDER BY x.latency_ms)                  AS latency_p50,
  PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY x.latency_ms)                  AS latency_p95,
  AVG(CAST(x.result_bytes AS DOUBLE PRECISION))                               AS bytes_avg,
  PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY x.result_bytes)                AS bytes_p95,
  SUM(x.token_share)                                             AS attributed_tokens_estimate,
  SUM(CASE WHEN x.seq - x.last_error_seq <= 3 THEN 1 ELSE 0 END)              AS retries,
  MIN(x.ts)                                      AS first_seen,
  MAX(x.ts)                                      AS last_seen
FROM (
  SELECT
    m.pattern_id, t.session_id, t.is_error, t.status, t.latency_ms, t.result_bytes, t.ts,
    q.seq, q.token_share,
    MAX(CASE WHEN t.is_error THEN q.seq END) OVER (
      PARTITION BY m.pattern_id, q.session_id, q.agent_id
      ORDER BY q.seq ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS last_error_seq
  FROM tool_call_match m
  JOIN tool_call t ON t.id = m.tool_call_id
  JOIN tool_call_sequence q ON q.tool_call_id = t.id
) x
JOIN pattern p ON p.id = x.pattern_id
GROUP BY x.pattern_id, p.name;
