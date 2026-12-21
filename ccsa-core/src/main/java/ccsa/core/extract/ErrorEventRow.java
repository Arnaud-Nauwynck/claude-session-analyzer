package ccsa.core.extract;

import java.time.Instant;

/**
 * One row per error or interruption of a session (E07). Sources, by kind: {@code TOOL_ERROR} a
 * tool result with {@code is_error}; {@code TOOL_REJECTED} a tool result the user rejected; {@code
 * USER_INTERRUPT} a user text saying the request was interrupted; {@code API_ERROR} an assistant
 * entry flagged {@code isApiErrorMessage} (or whose text starts with {@code API Error:}), or a
 * system entry whose subtype names an error; {@code ORPHAN_TOOL_USE} a tool use with no result.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry the event comes from
 * @param toolUseId the tool use id, or null when the event is not about a tool call
 * @param ts the timestamp of the entry, or null
 * @param kind the kind of event
 * @param tool the tool name when known, else null
 * @param messageHead the text of the event, single-lined and cut to 512 characters, or null
 */
public record ErrorEventRow(
    String sessionId,
    String agentId,
    String entryUuid,
    String toolUseId,
    Instant ts,
    Kind kind,
    String tool,
    String messageHead) {

  /** The kinds of error events. */
  public enum Kind {
    TOOL_ERROR,
    API_ERROR,
    USER_INTERRUPT,
    TOOL_REJECTED,
    ORPHAN_TOOL_USE
  }
}
