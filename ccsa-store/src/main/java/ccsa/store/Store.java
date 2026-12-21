package ccsa.store;

import ccsa.core.Ccsa;

/** Placeholder for the H2-backed store; the schema and ingest writer come in phase 2. */
public final class Store {
  private Store() {}

  /** Default database directory name under the user home. */
  public static String homeDirName() {
    return "." + Ccsa.name();
  }
}
