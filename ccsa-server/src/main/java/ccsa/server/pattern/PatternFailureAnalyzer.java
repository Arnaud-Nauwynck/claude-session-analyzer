package ccsa.server.pattern;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Makes Spring Boot print the pattern file's problems at startup in place of a stack trace. */
final class PatternFailureAnalyzer extends AbstractFailureAnalyzer<PatternStartupException> {

  @Override
  protected FailureAnalysis analyze(Throwable rootFailure, PatternStartupException cause) {
    StringBuilder description =
        new StringBuilder("The pattern file ").append(cause.source()).append(" is not usable:\n");
    for (String error : cause.errors()) {
      description.append("\n  - ").append(error);
    }
    return new FailureAnalysis(
        description.toString(),
        "Fix the file, or set " + PatternConfiguration.FILE_PROPERTY + " to another pattern file.",
        cause);
  }
}
