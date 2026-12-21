package ccsa.core.pattern;

import ccsa.core.session.ToolCall;
import java.util.List;

/** Classifies tool calls by user-defined patterns. */
public interface PatternMatcher {

  /**
   * The patterns of a tool call: one in {@link MatchMode#FIRST}, every matching one in {@link
   * MatchMode#ALL}; {@link PatternId#UNCLASSIFIED} when none matches. Never empty.
   */
  List<PatternId> match(ToolCall call);
}
