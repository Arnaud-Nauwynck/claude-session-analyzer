package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.grid.RegexFunctions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DatabaseTest {

  @TempDir Path home;

  @Test
  void jdbcUrlIsSharedAndAutoServer() {
    String url = Database.jdbcUrl(home, Database.DEFAULT_CACHE_SIZE_KB);
    assertThat(url)
        .startsWith("jdbc:h2:file:" + Database.dbBase(home))
        .contains(";AUTO_SERVER=TRUE")
        .contains(";WRITE_DELAY=0")
        .endsWith(";CACHE_SIZE=262144");
    assertThat(Database.DEFAULT_CACHE_SIZE_KB).isEqualTo(262_144L);
    assertThat(Database.POOL_SIZE).isEqualTo(10);
  }

  @Test
  void daysAreUtcWhateverTheJvmZone() throws Exception {
    TimeZone zone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
    try (Database db = Database.open(home);
        Connection c = db.dataSource().getConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT CAST(CAST('2026-01-01 23:30:01+00' AS TIMESTAMP WITH TIME ZONE) AS DATE)")) {
      assertThat(rs.next()).isTrue();
      assertThat(rs.getString(1)).isEqualTo("2026-01-01");
    } finally {
      TimeZone.setDefault(zone);
    }
  }

  @Test
  void defaultBackupFileUsesDate() {
    Path file = Database.defaultBackupFile(home, LocalDate.of(2026, 12, 22));
    assertThat(file.getFileName().toString()).isEqualTo("ccsa-2026-12-22.zip");
    assertThat(file.getParent().getFileName().toString()).isEqualTo("backup");
  }

  @Test
  void twoDataSourcesOpenTheSameFileConcurrently() throws Exception {
    // Simulates the CLI and the server: two pools on the same file, opened at the same time.
    CompletableFuture<Database> a = CompletableFuture.supplyAsync(() -> Database.open(home));
    CompletableFuture<Database> b = CompletableFuture.supplyAsync(() -> Database.open(home));
    try (Database cli = a.get();
        Database server = b.get()) {
      cli.write(
          () -> {
            try (Connection c = cli.dataSource().getConnection();
                PreparedStatement ps =
                    c.prepareStatement("INSERT INTO project (encoded_dir, cwd) VALUES (?, ?)")) {
              ps.setString(1, "-work-demo");
              ps.setString(2, "/work/demo");
              return ps.executeUpdate();
            }
          });
      try (Connection c = server.dataSource().getConnection();
          PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM project");
          ResultSet rs = ps.executeQuery()) {
        assertThat(rs.next()).isTrue();
        assertThat(rs.getInt(1)).isEqualTo(1);
      }
    }
  }

  @Test
  void sqlFunctionsCanBeRegisteredByConcurrentConnections() throws Exception {
    int connections = Database.POOL_SIZE / 2;
    ExecutorService threads = Executors.newFixedThreadPool(connections);
    try (Database db = Database.open(home);
        Connection admin = db.dataSource().getConnection();
        Statement drop = admin.createStatement()) {
      for (int round = 0; round < 200; round++) {
        drop.execute("DROP ALIAS CCSA_REGEXP");
        CyclicBarrier start = new CyclicBarrier(connections);
        List<Future<?>> done = new ArrayList<>();
        for (int i = 0; i < connections; i++) {
          done.add(
              threads.submit(
                  () -> {
                    try (Connection c = db.dataSource().getConnection()) {
                      start.await();
                      RegexFunctions.register(c);
                    }
                    return null;
                  }));
        }
        for (Future<?> f : done) {
          f.get();
        }
      }
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  void backupCreatesZip() throws Exception {
    try (Database db = Database.open(home)) {
      Path zip = home.resolve("backup").resolve("test.zip");
      Path written = db.backup(zip);
      assertThat(written).isEqualTo(zip.toAbsolutePath().normalize());
      assertThat(Files.size(zip)).isPositive();
      byte[] head = Files.readAllBytes(zip);
      // zip local file header magic "PK\003\004"
      assertThat(head[0]).isEqualTo((byte) 'P');
      assertThat(head[1]).isEqualTo((byte) 'K');
    }
  }

  @Test
  void compactShrinksAfterDeletes() throws Exception {
    String longCwd = "x".repeat(4000);
    try (Database db = Database.open(home)) {
      db.write(
          () -> {
            try (Connection c = db.dataSource().getConnection();
                PreparedStatement ps =
                    c.prepareStatement("INSERT INTO project (encoded_dir, cwd) VALUES (?, ?)")) {
              for (int i = 0; i < 3000; i++) {
                ps.setString(1, "dir-" + i);
                ps.setString(2, longCwd + i);
                ps.addBatch();
              }
              return ps.executeBatch().length;
            }
          });
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.execute("DELETE FROM project");
      }
    }
    long before = Files.size(Database.dbFile(home));

    assertThat(Database.compact(home)).isTrue();

    long after = Files.size(Database.dbFile(home));
    assertThat(after).isLessThan(before);
  }

  @Test
  void compactWithoutDatabaseDoesNothing() throws Exception {
    assertThat(Database.compact(home)).isFalse();
    assertThat(Files.exists(Database.dbFile(home))).isFalse();
  }
}
