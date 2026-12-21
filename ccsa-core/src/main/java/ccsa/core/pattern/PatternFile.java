package ccsa.core.pattern;

import java.util.List;

/**
 * A pattern file as written, such as {@code .ccsa/patterns.yaml}.
 *
 * @param version the file format version; {@link #CURRENT_VERSION}
 * @param matchMode how many patterns a tool call is classified by
 * @param builtinPack whether the built-in pattern pack is part of the effective set
 * @param patterns the patterns the file defines; a name equal to a built-in pattern overrides it
 */
public record PatternFile(
    int version, MatchMode matchMode, boolean builtinPack, List<PatternDef> patterns) {

  /** The only format version this code reads and writes. */
  public static final int CURRENT_VERSION = 1;

  /** A file with the built-in pack on, no patterns of its own, and the default match mode. */
  public static PatternFile empty() {
    return new PatternFile(CURRENT_VERSION, MatchMode.FIRST, true, List.of());
  }
}
