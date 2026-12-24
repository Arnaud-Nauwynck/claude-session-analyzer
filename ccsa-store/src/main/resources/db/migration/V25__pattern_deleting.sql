-- A deleted pattern keeps its row until the re-match job has given its calls to other patterns. The
-- flag lets a restarted server finish a deletion that the job did not.
ALTER TABLE pattern ADD COLUMN IF NOT EXISTS deleting BOOLEAN NOT NULL DEFAULT FALSE;
