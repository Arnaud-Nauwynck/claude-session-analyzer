package ccsa.core.schema;

/**
 * Filter widget for a column. {@link #AUTO} is only valid in {@link Column#filter()}; {@link
 * RowSchema} always resolves it to one of the other values.
 */
public enum FilterType {
  AUTO,
  TEXT,
  NUMBER,
  DATE,
  MULTI,
  NONE
}
