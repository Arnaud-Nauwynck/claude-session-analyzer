package ccsa.core;

/** Entry point and version information for the ccsa core library. */
public final class Ccsa {
  /** Short name of the tool. */
  public static final String NAME = "ccsa";

  private Ccsa() {}

  /** Returns the library name. */
  public static String name() {
    return NAME;
  }
}
