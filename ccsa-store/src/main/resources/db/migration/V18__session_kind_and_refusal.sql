-- E01: the kind of session, such as "bg".
ALTER TABLE session ADD COLUMN IF NOT EXISTS session_kind VARCHAR(32);

-- E07: details of refused tool calls.
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS denial_asked_later BOOLEAN;
ALTER TABLE error_event ADD COLUMN IF NOT EXISTS refusal_reason VARCHAR(1024);
