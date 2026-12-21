package ccsa.core.pattern;

/**
 * The pattern a tool call was classified by.
 *
 * @param name the pattern name, or {@link #UNCLASSIFIED}
 * @param group the pattern's group, or null
 */
public record PatternId(String name, String group) {

  /** The name given to a call no pattern matches. */
  public static final String UNCLASSIFIED_NAME = "(unclassified)";

  /** The id of a call no pattern matches. */
  public static final PatternId UNCLASSIFIED = new PatternId(UNCLASSIFIED_NAME, null);
}
