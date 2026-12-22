-- Paths whose dir_stat and dir_total rows are stale. The indexer adds them in the transaction of
-- each session and recomputes them once at the end of the run; rows left by a killed run are
-- picked up by the next one.
CREATE TABLE IF NOT EXISTS dir_dirty (
  path_id  BIGINT PRIMARY KEY
);
