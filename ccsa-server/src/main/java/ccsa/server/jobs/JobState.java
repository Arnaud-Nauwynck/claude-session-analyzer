package ccsa.server.jobs;

/** Lifecycle of a background job. */
public enum JobState {
  QUEUED,
  RUNNING,
  SUCCEEDED,
  FAILED;

  /** True for the states a job never leaves. */
  public boolean isTerminal() {
    return this == SUCCEEDED || this == FAILED;
  }
}
