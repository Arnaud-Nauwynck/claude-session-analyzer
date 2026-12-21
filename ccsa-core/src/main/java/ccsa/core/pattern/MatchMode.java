package ccsa.core.pattern;

/** How many patterns a tool call is classified by. */
public enum MatchMode {
  /** Only the highest-priority matching pattern; ties go to the lower name. The default. */
  FIRST,
  /** Every matching pattern. */
  ALL
}
