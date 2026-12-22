-- tool_call_sequence was a window-function view. H2 cannot push a join predicate into it, so the
-- pattern statistics evaluated it once per matched call. It is now a table that ingest fills for
-- one session at a time, in the transaction that writes the calls of that session.
-- DROP TABLE IF EXISTS also drops a view of that name (H2 2.3), and DROP VIEW IF EXISTS does not
-- drop a table. So this statement works whether the first version of the table was the view of
-- version 3 or a table that an earlier, killed run created. The table is derived from tool_call,
-- so it is recreated and filled again.
DROP VIEW IF EXISTS pattern_stat;
DROP TABLE IF EXISTS tool_call_sequence;

CREATE INDEX IF NOT EXISTS assistant_turn_message_idx ON assistant_turn (session_id, message_id);

-- The position of every call in its session and agent, its token share and its model.
CREATE TABLE tool_call_sequence (
  tool_call_id  BIGINT PRIMARY KEY REFERENCES tool_call (id) ON DELETE CASCADE,
  seq           BIGINT NOT NULL,
  token_share   DOUBLE PRECISION,
  model         VARCHAR(256)
);

INSERT INTO tool_call_sequence (tool_call_id, seq, token_share, model)
SELECT
  t.id,
  ROW_NUMBER() OVER (PARTITION BY t.session_id, t.agent_id ORDER BY t.ts, t.id),
  CAST((SELECT MAX(a.output_tokens) FROM assistant_turn a
         WHERE a.session_id = t.session_id AND a.message_id = t.assistant_message_id)
       AS DOUBLE PRECISION)
    / COUNT(*) OVER (PARTITION BY t.session_id, t.assistant_message_id),
  (SELECT MAX(a.model) FROM assistant_turn a
    WHERE a.session_id = t.session_id AND a.message_id = t.assistant_message_id)
FROM tool_call t;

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
      PARTITION BY m.pattern_id, t.session_id, t.agent_id
      ORDER BY q.seq ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS last_error_seq
  FROM tool_call_match m
  JOIN tool_call t ON t.id = m.tool_call_id
  JOIN tool_call_sequence q ON q.tool_call_id = t.id
) x
JOIN pattern p ON p.id = x.pattern_id
GROUP BY x.pattern_id, p.name;
