package ccsa.core.pattern;

import java.util.List;

/** Thrown when one or more patterns do not compile. Carries every error, not only the first. */
public final class PatternException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final transient List<PatternError> errors;

  public PatternException(List<PatternError> errors) {
    super(errors.size() + " pattern error(s): " + errors);
    this.errors = List.copyOf(errors);
  }

  public List<PatternError> errors() {
    return errors;
  }
}
