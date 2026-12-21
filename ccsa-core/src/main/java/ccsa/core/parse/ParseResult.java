package ccsa.core.parse;

import java.util.List;

/**
 * Outcome of one {@link SessionFileParser} pass.
 *
 * @param entries number of entries passed to the sink
 * @param lastCompleteOffset byte offset just after the last newline-terminated line; the next
 *     incremental run starts here
 * @param nextLineNo line number of the line at {@code lastCompleteOffset}
 * @param skipped complete lines that were not entries, in file order
 * @param warning non-null when the requested start offset was unusable and the file was re-parsed
 *     from offset 0; otherwise null
 */
public record ParseResult(
    long entries,
    long lastCompleteOffset,
    long nextLineNo,
    List<SkippedLine> skipped,
    String warning) {

  /**
   * A complete line that was not parsed into an entry.
   *
   * @param lineNo 1-based line number in the file
   * @param offset byte offset of the line start
   * @param reason why the line was skipped
   */
  public record SkippedLine(long lineNo, long offset, String reason) {}
}
