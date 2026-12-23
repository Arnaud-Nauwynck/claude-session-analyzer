package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * H2 auto-commits DDL, so a process killed during a migration leaves the schema changed but no
 * {@code flyway_schema_history} row for that migration. The next open migrates the same script
 * again on the changed schema, which must succeed.
 */
class MigrationRerunTest {

  private static final int LATEST_VERSION = 18;

  @TempDir Path dir;

  @Test
  void eachMigrationCanRunAgainAfterItsHistoryRowIsLost() throws SQLException {
    for (int version = 1; version <= LATEST_VERSION; version++) {
      String url = "jdbc:h2:file:" + dir.resolve("v" + version).toAbsolutePath();
      Migrations.migrate(url, String.valueOf(version));
      try (Connection c = DriverManager.getConnection(url, "sa", "");
          Statement st = c.createStatement()) {
        st.execute("DELETE FROM \"flyway_schema_history\" WHERE \"version\" = '" + version + "'");
      }

      Migrations.migrate(url);

      assertThat(
              count(
                  url,
                  "SELECT COUNT(*) FROM \"flyway_schema_history\" WHERE \"version\" IS NOT NULL"))
          .as("history rows after rerunning version %d", version)
          .isEqualTo(LATEST_VERSION);
    }
  }

  @Test
  void databaseOpensWhenAppliedScriptChecksumsDiffer(@TempDir Path home) throws SQLException {
    try (Database db = Database.open(home)) {
      assertThat(db.home()).isNotNull();
    }
    String url = "jdbc:h2:file:" + Database.dbBase(home.toAbsolutePath());
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement()) {
      st.execute("UPDATE \"flyway_schema_history\" SET \"checksum\" = 0 WHERE \"version\" = '1'");
    }

    try (Database db = Database.open(home)) {
      assertThat(db.home()).isNotNull();
    }
  }

  private static long count(String url, String sql) throws SQLException {
    try (Connection c = DriverManager.getConnection(url, "sa", "");
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }
}
