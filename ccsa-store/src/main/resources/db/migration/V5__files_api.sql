-- E18 Files API. The unfiltered rollup gets the line counters of edits, and totals over all kinds:
-- distinct files and sessions cannot be summed from the rows per kind.
ALTER TABLE dir_stat ADD COLUMN IF NOT EXISTS lines_added BIGINT DEFAULT 0 NOT NULL;
ALTER TABLE dir_stat ADD COLUMN IF NOT EXISTS lines_removed BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE IF NOT EXISTS dir_total (
  path_id   BIGINT PRIMARY KEY REFERENCES path (id),
  files     BIGINT NOT NULL,
  sessions  BIGINT NOT NULL
);

MERGE INTO dir_stat d
USING (
  SELECT pc.ancestor_id AS path_id, fe.kind AS kind,
    COALESCE(SUM(fe.lines_added), 0) AS added, COALESCE(SUM(fe.lines_removed), 0) AS removed
  FROM file_event fe JOIN path_closure pc ON pc.descendant_id = fe.path_id
  GROUP BY pc.ancestor_id, fe.kind
) x ON (d.path_id = x.path_id AND d.kind = x.kind)
WHEN MATCHED THEN UPDATE SET d.lines_added = x.added, d.lines_removed = x.removed;

-- Derived from file_event, so it is recomputed whole: a rerun after a killed migration must not
-- insert the same paths twice.
DELETE FROM dir_total;

INSERT INTO dir_total (path_id, files, sessions)
SELECT pc.ancestor_id, COUNT(DISTINCT fe.path_id), COUNT(DISTINCT fe.session_id)
FROM file_event fe JOIN path_closure pc ON pc.descendant_id = fe.path_id
GROUP BY pc.ancestor_id;

-- File events name their call by tool_use_id.
CREATE INDEX IF NOT EXISTS tool_call_use_id_idx ON tool_call (tool_use_id);

-- The syntax of the rule's pattern, as in the pattern file.
ALTER TABLE file_rule ADD COLUMN IF NOT EXISTS syntax VARCHAR(32) DEFAULT 'RULE' NOT NULL;
