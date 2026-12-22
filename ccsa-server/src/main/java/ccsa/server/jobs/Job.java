package ccsa.server.jobs;

import java.time.Instant;

/**
 * A background job as persisted in the {@code job} table.
 *
 * @param id the job id
 * @param kind what the job does, for example {@code reindex}
 * @param state the current state
 * @param progress units done so far
 * @param total units in all (0 while unknown)
 * @param started when the job was submitted
 * @param finished when the job ended; null while it runs
 * @param error the failure, when the state is {@link JobState#FAILED}
 */
public record Job(
    long id,
    String kind,
    JobState state,
    long progress,
    long total,
    Instant started,
    Instant finished,
    String error) {

  /** True once the job has succeeded or failed. */
  public boolean isTerminal() {
    return state.isTerminal();
  }
}
