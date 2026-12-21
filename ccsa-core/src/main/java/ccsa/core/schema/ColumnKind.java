package ccsa.core.schema;

/** How a column's values are stored and serialized. */
public enum ColumnKind {
  STRING,
  TEXT,
  INT,
  LONG,
  DOUBLE,
  BOOL,
  INSTANT,
  DURATION,
  ENUM,
  JSON,
  STRING_ARRAY
}
