package ccsa.core.pattern;

import ccsa.core.session.ToolCall;

/** Which outcomes of a tool call a pattern applies to. */
public enum ResultFilter {
  /** Only calls whose result arrived and is not an error. */
  OK,
  /** Only calls whose result is an error. */
  ERROR,
  /** Every call. */
  ANY;

  /** Whether a call with this status is in scope. */
  public boolean accepts(ToolCall.Status status) {
    return switch (this) {
      case ANY -> true;
      case OK -> status == ToolCall.Status.OK;
      case ERROR -> status == ToolCall.Status.ERROR;
    };
  }
}
