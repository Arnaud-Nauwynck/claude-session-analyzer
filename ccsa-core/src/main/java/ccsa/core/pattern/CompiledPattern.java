package ccsa.core.pattern;

import ccsa.core.session.ToolCall;
import com.google.re2j.Pattern;
import java.util.List;

/** One compiled pattern: its id, priority, the tool names it applies to, and its test. */
record CompiledPattern(
    PatternId id,
    int priority,
    List<Pattern> toolGlobs,
    ResultFilter resultFilter,
    CallTest test) {

  /** A test of one tool call, after the tool name and outcome have been checked. */
  @FunctionalInterface
  interface CallTest {
    boolean test(ToolCall call);
  }

  boolean appliesTo(String tool) {
    for (Pattern g : toolGlobs) {
      if (g.matcher(tool).matches()) {
        return true;
      }
    }
    return false;
  }
}
