-- Settings changed through the API, such as the pattern match mode. A missing row means that the
-- default applies (for the match mode, the one of the pattern file).
CREATE TABLE IF NOT EXISTS app_setting (
  name     VARCHAR(64) PRIMARY KEY,
  setting  VARCHAR(256) NOT NULL
);
