package ccsa.server.pattern;

import java.nio.file.Path;
import java.util.List;

/** The server cannot start because its pattern file is unreadable or invalid. */
final class PatternStartupException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final transient Path source;
  private final transient List<String> errors;

  PatternStartupException(Path source, List<String> errors, Throwable cause) {
    super(source + ": " + String.join("; ", errors), cause);
    this.source = source;
    this.errors = List.copyOf(errors);
  }

  Path source() {
    return source;
  }

  /** Every problem found, not only the first. */
  List<String> errors() {
    return errors;
  }
}
