-- E01: the successor session named by a "continued-in" entry.
ALTER TABLE session ADD COLUMN IF NOT EXISTS continued_in_session_id VARCHAR(128);

-- E07: details of API error entries.
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS api_error VARCHAR(128);
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS api_error_type VARCHAR(128);
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS api_error_status INTEGER;
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS limit_kind VARCHAR(64);
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS quota_type VARCHAR(64);
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS quota_resets_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS failed_response_had_no_tool_call BOOLEAN;
