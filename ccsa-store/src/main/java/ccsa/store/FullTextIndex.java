package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Suspends the V15 full-text index for a bulk load and builds it again afterwards. Building it once
 * over the loaded rows is much cheaper than keeping it in step row by row with its triggers (see
 * docs/perf.md). Searches find nothing while it is suspended.
 *
 * <p>A row of {@code app_setting} records the suspension, so that the run after a killed one builds
 * the index again, whether the index is missing or only partly built.
 */
final class FullTextIndex implements AutoCloseable {

  static final String SETTING = "full_text_suspended";

  /** The indexed table and column pairs of V15. */
  private static final String[][] INDEXES = {
    {"PROMPT", "TEXT"}, {"ASSISTANT_TEXT", "TEXT"}, {"BASH_CMD", "COMMAND"}
  };

  private final Database db;
  private boolean suspended;

  private FullTextIndex(Database db, boolean suspended) {
    this.db = db;
    this.suspended = suspended;
  }

  /**
   * Suspends the index when {@code bulk} is true, or when an earlier run left it suspended. {@link
   * #close} then builds it.
   */
  static FullTextIndex suspendIf(Database db, boolean bulk) {
    boolean suspend = bulk || isSuspended(db);
    if (suspend) {
      db.write(
          () -> {
            try (Connection c = db.dataSource().getConnection();
                Statement st = c.createStatement()) {
              // The marker first: a kill between the two statements still leads to a rebuild.
              st.execute(
                  "MERGE INTO app_setting (name, setting) KEY (name) VALUES ('"
                      + SETTING
                      + "', 'true')");
              drop(st);
            }
            return null;
          });
    }
    return new FullTextIndex(db, suspend);
  }

  static boolean isSuspended(Database db) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_setting WHERE name = ?")) {
      ps.setString(1, SETTING);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read app_setting", e);
    }
  }

  /** Builds a suspended index over all rows; does nothing otherwise, or the second time. */
  @Override
  public void close() {
    if (!suspended) {
      return;
    }
    suspended = false;
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              Statement st = c.createStatement()) {
            // Creating an index that exists fails.
            drop(st);
            for (String[] index : INDEXES) {
              st.execute("CALL FT_CREATE_INDEX('PUBLIC', '" + index[0] + "', '" + index[1] + "')");
            }
            st.execute("DELETE FROM app_setting WHERE name = '" + SETTING + "'");
          }
          return null;
        });
  }

  private static void drop(Statement st) throws SQLException {
    for (String[] index : INDEXES) {
      st.execute("CALL FT_DROP_INDEX('PUBLIC', '" + index[0] + "')");
    }
  }
}
