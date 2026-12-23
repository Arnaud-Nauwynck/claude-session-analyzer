-- The working directory of the call's tool_use entry: relative paths start from it when file
-- access rules are re-applied. NULL for rows written before; they fall back to the session's cwd.
ALTER TABLE tool_call ADD COLUMN IF NOT EXISTS cwd VARCHAR(4096);
