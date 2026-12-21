package ccsa.core.context;

import java.util.List;

/**
 * User-defined tool patterns available to extractors. Empty until the pattern matcher exists; it
 * then fills this in.
 *
 * @param patterns the pattern ids in definition order
 */
public record PatternSet(List<String> patterns) {

  /** No patterns. */
  public static final PatternSet EMPTY = new PatternSet(List.of());

  public PatternSet {
    patterns = List.copyOf(patterns);
  }
}
