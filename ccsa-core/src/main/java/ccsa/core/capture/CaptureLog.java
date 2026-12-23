package ccsa.core.capture;

import java.time.Instant;
import java.util.List;

/**
 * The file changes of one session as recorded by ccsa-hook (PRD "Live capture").
 *
 * @param changes the changes, in the order they were logged
 */
public record CaptureLog(List<Change> changes) {

  /** A session without capture. */
  public static final CaptureLog EMPTY = new CaptureLog(List.of());

  public CaptureLog {
    changes = List.copyOf(changes);
  }

  /** What a change is the difference of. */
  public enum Scope {
    /** One Bash call: the snapshots before and after it. */
    CALL,
    /** The whole session: its start against its end. */
    SESSION
  }

  /** What happened to the path. */
  public enum Op {
    CREATED,
    MODIFIED,
    DELETED
  }

  /**
   * One changed path.
   *
   * @param scope a call, or the session net change
   * @param toolUseId the Bash call, or null when the hook had none or for the session net change
   * @param command the command of the call, or null
   * @param path the absolute path
   * @param op what happened to it
   * @param ts when the change was recorded (the end of the call or session), or null
   */
  public record Change(
      Scope scope, String toolUseId, String command, String path, Op op, Instant ts) {}
}
