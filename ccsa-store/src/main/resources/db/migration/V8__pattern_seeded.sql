-- The names of the patterns that were seeded from a pattern source (the built-in pack or the
-- pattern file) at least once. Seeding inserts a pattern only when its name is not here yet, so a
-- built-in or file pattern that was edited or deleted through the API is not reset or recreated
-- by the next index run.
CREATE TABLE IF NOT EXISTS pattern_seeded (
  name  VARCHAR(256) PRIMARY KEY
);

-- Patterns that already exist when this migration runs were seeded before, so they are recorded
-- as seeded: an edit or a deletion made before the upgrade is kept. Recomputed whole, so a rerun
-- after a killed migration does not hit the primary key.
DELETE FROM pattern_seeded;

INSERT INTO pattern_seeded (name) SELECT name FROM pattern;
