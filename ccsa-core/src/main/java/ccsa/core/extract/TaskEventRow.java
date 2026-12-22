package ccsa.core.extract;

import java.time.Instant;

/**
 * One task status change of a session (E09). Sources, by {@code source}: {@code TODO_WRITE} a
 * status change in a {@code TodoWrite} snapshot (the todo's normalized content is the key); {@code
 * TASK_CREATE} a {@code TaskCreate} call, which starts the task as {@code pending}; {@code
 * TASK_UPDATE} a {@code TaskUpdate} call that changes the status of the task named by {@code
 * taskId}.
 *
 * <p>Only changes are rows: a todo or task whose status is the same as before produces no row.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the entry holding the tool use
 * @param toolUseId the tool use id
 * @param ts the timestamp of the entry, or null
 * @param source the tool that produced the change
 * @param taskKey the stable key: the task id when the tool gives one, else the normalized content
 * @param title the task subject or todo content, or null when unknown
 * @param fromStatus the status before the change, or null when the task is new
 * @param status the status after the change
 * @param isFinal true on the last row of each task (per agent, source family and key)
 */
public record TaskEventRow(
    String sessionId,
    String agentId,
    String entryUuid,
    String toolUseId,
    Instant ts,
    Source source,
    String taskKey,
    String title,
    String fromStatus,
    String status,
    boolean isFinal) {

  /** The tool that produced a task change. */
  public enum Source {
    TODO_WRITE,
    TASK_CREATE,
    TASK_UPDATE
  }
}
