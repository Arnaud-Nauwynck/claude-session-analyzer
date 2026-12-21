package ccsa.core.pattern;

import java.util.List;

/** Thrown when a pattern file is not valid. Carries every problem found, not only the first. */
public final class PatternFileException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final List<String> errors;

  public PatternFileException(List<String> errors) {
    super(errors.size() + " pattern file error(s): " + String.join("; ", errors));
    this.errors = List.copyOf(errors);
  }

  /** Each problem, as {@code location: message}. */
  public List<String> errors() {
    return errors;
  }
}
