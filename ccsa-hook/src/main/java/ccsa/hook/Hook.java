package ccsa.hook;

/** Placeholder for the Bash side-effect capture hook (phase 4). */
public final class Hook {
  private Hook() {}

  /** The hook never blocks Claude Code: it always exits with this code. */
  public static int exitCode() {
    return 0;
  }
}
