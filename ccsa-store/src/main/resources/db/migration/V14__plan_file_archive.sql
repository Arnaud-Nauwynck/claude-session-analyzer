-- E11: the content of the plans/*.md file matched to a plan. Claude Code deletes those files, so this
-- is the only copy left. It has no foreign key to session on purpose: indexing a session again, or a
-- rebuild, replaces the plan rows and must keep these.
CREATE TABLE IF NOT EXISTS plan_file_archive (
  session_id   VARCHAR(128) NOT NULL,
  tool_use_id  VARCHAR(128) NOT NULL,
  plan_file    VARCHAR NOT NULL,
  mtime        TIMESTAMP WITH TIME ZONE,
  content      CLOB NOT NULL,
  PRIMARY KEY (session_id, tool_use_id)
);
