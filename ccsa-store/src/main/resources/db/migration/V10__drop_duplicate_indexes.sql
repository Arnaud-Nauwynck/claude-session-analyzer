-- H2 creates an index for every foreign key that has none yet. These tables declared the foreign
-- key first, so each index below is a second copy of the constraint's own index (or of a prefix of
-- one). The copies take disk space and slow down every ingest write; queries use the constraint
-- index instead.
DROP INDEX IF EXISTS assistant_turn_session_idx;
DROP INDEX IF EXISTS bash_cmd_session_idx;
DROP INDEX IF EXISTS error_event_session_idx;
DROP INDEX IF EXISTS file_event_session_idx;
DROP INDEX IF EXISTS prompt_session_idx;
DROP INDEX IF EXISTS task_event_session;
DROP INDEX IF EXISTS path_closure_ancestor_idx;
