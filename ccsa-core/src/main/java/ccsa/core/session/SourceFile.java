package ccsa.core.session;

import ccsa.core.model.Entry;
import ccsa.core.parse.SessionFileParser;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One parsed JSONL file that belongs to a session: the main file, a subagent file, or a resumed
 * predecessor.
 *
 * @param path the file the entries were read from
 * @param entries the entries in file order
 */
public record SourceFile(Path path, List<Entry> entries) {

  public SourceFile {
    entries = List.copyOf(entries);
  }

  /** Parses one file with {@link SessionFileParser}. Skipped lines are not included. */
  public static SourceFile read(Path file) throws IOException {
    List<Entry> entries = new ArrayList<>();
    SessionFileParser.parse(file, entries::add);
    return new SourceFile(file, entries);
  }
}
