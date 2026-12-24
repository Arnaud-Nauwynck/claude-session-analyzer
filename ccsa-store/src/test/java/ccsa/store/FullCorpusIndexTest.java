package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Indexes all fixtures as one corpus: every way to read it again must give the same rows. */
class FullCorpusIndexTest {

  /** References to generated ids, which a rebuild changes, and what they stand for. */
  private static final Map<String, String> NATURAL_KEYS =
      Map.of(
          "project_id", "(SELECT p.encoded_dir FROM project p WHERE p.id = t.project_id)",
          "path_id", path("path_id"),
          "parent_id", path("parent_id"),
          "ancestor_id", path("ancestor_id"),
          "descendant_id", path("descendant_id"),
          "pattern_id", "(SELECT p.name FROM pattern p WHERE p.id = t.pattern_id)",
          "tool_call_id",
              "(SELECT c.session_id || '/' || c.tool_use_id FROM tool_call c"
                  + " WHERE c.id = t.tool_call_id)");

  @TempDir Path dir;

  private static String path(String column) {
    return "(SELECT j.encoded_dir || ':' || p.rel_path FROM path p"
        + " JOIN project j ON j.id = p.project_id WHERE p.id = t."
        + column
        + ")";
  }

  @Test
  void indexReindexAndRebuildGiveEqualRows() throws Exception {
    Path config = writeCorpus();
    try (Database db = Database.open(dir.resolve("home"))) {
      writeCapture(db.home());
      Indexer indexer =
          new Indexer(
              db,
              ExtractorRegistry.load(),
              ExtractContext.of(
                  "/home/user",
                  config.toString(),
                  cwd -> cwd,
                  Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)),
              4,
              new Archive(db.home().resolve("archive")));

      Indexer.Report first = indexer.index(config, false, line -> {});
      assertThat(first.errors()).isEmpty();
      assertThat(first.sessionsIndexed()).isEqualTo(first.sessionsFound()).isGreaterThan(35);
      Map<String, List<String>> rows = dump(db);
      rows.forEach(
          (table, content) -> {
            if (!table.equals("dir_dirty")) { // the work list of a run, empty after it
              assertThat(content).as("rows of %s", table).isNotEmpty();
            }
          });

      assertThat(indexer.index(config, false, line -> {}).sessionsIndexed()).isZero();
      assertSameRows("unchanged", db, rows);

      db.inTransaction(
          c -> {
            try (Statement st = c.createStatement()) {
              return st.executeUpdate("UPDATE session SET extractor_version = 0");
            }
          });
      assertAllRead(indexer.index(config, false, line -> {}), first);
      assertSameRows("re-index", db, rows);

      // twice: the second one starts from the rows of a rebuild
      for (int run = 1; run <= 2; run++) {
        assertAllRead(indexer.index(config, true, line -> {}), first);
        assertSameRows("rebuild " + run, db, rows);
      }
    }
  }

  private static void assertAllRead(Indexer.Report report, Indexer.Report first) {
    assertThat(report.errors()).isEmpty();
    assertThat(report.sessionsIndexed()).isEqualTo(first.sessionsFound());
    assertThat(report.entries()).isEqualTo(first.entries());
  }

  /**
   * Each fixture under a project directory of its own: some of them use the same session id in the
   * same directory.
   */
  private Path writeCorpus() throws IOException {
    Path config = dir.resolve("claude");
    for (String fixture : Corpus.fixtures()) {
      Path projects = Corpus.path(fixture).resolve("claude/projects");
      if (!Files.isDirectory(projects)) {
        continue;
      }
      try (Stream<Path> walk = Files.walk(projects)) {
        for (Path file : walk.filter(Files::isRegularFile).toList()) {
          Path relative = projects.relativize(file);
          Path target =
              config
                  .resolve("projects")
                  .resolve(relative.getName(0) + "-" + fixture)
                  .resolve(relative.subpath(1, relative.getNameCount()).toString());
          Files.createDirectories(target.getParent());
          Files.copy(file, target);
        }
      }
    }
    return config;
  }

  /** A hook capture log, the only source of {@code capture_file} and {@code bash_side_effect}. */
  private static void writeCapture(Path home) throws IOException {
    String session = "11111111-0000-4000-8000-000000000001";
    Files.createDirectories(home.resolve("capture"));
    Files.writeString(
        home.resolve("capture").resolve(session + ".jsonl"),
        "{\"kind\":\"session-change\",\"sessionId\":\""
            + session
            + "\",\"path\":\"/home/user/proj/bg.log\",\"relPath\":\"bg.log\",\"op\":\"created\","
            + "\"ts\":\"2026-01-01T10:09:00Z\"}\n");
  }

  private static void assertSameRows(String step, Database db, Map<String, List<String>> expected)
      throws SQLException {
    Map<String, List<String>> actual = dump(db);
    for (String table : expected.keySet()) {
      assertThat(actual.get(table))
          .as("%s: rows of %s", step, table)
          .isEqualTo(expected.get(table));
    }
  }

  /** The rows of every indexed table, sorted, without generated ids. */
  private static Map<String, List<String>> dump(Database db) throws SQLException {
    Map<String, List<String>> tables = new LinkedHashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement()) {
      for (String table : Indexer.REBUILD_DELETE_ORDER) {
        List<String> columns = new ArrayList<>();
        try (ResultSet rs =
            st.executeQuery(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = 'PUBLIC'"
                    + " AND TABLE_NAME = '"
                    + table.toUpperCase(Locale.ROOT)
                    + "' AND COLUMN_NAME <> 'ID' ORDER BY ORDINAL_POSITION")) {
          while (rs.next()) {
            String column = rs.getString(1);
            columns.add(
                NATURAL_KEYS.getOrDefault(column.toLowerCase(Locale.ROOT), "t.\"" + column + "\""));
          }
        }
        List<String> rows = new ArrayList<>();
        try (ResultSet rs =
            st.executeQuery("SELECT " + String.join(", ", columns) + " FROM " + table + " t")) {
          while (rs.next()) {
            StringBuilder row = new StringBuilder();
            for (int i = 1; i <= columns.size(); i++) {
              row.append(rs.getString(i)).append('|');
            }
            rows.add(row.toString());
          }
        }
        rows.sort(null);
        tables.put(table, rows);
      }
    }
    return tables;
  }
}
