package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.extract.PlanFileReader;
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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The content of a matched plan file stays in the database after Claude Code deletes the file. */
class PlanArchiveTest {

  @TempDir Path dir;

  @Test
  void archivedPlanSurvivesDeletionReindexAndRebuild() throws IOException, SQLException {
    Path config = dir.resolve("claude");
    Path planFile = config.resolve("plans/x.md");
    Files.createDirectories(planFile.getParent());
    Files.writeString(planFile, "# Plan A");
    Path session = config.resolve("projects/p/s1.jsonl");
    Files.createDirectories(session.getParent());
    // One call with its text, one that only follows a write of the plan file.
    Files.writeString(
        session,
        call(1, "ExitPlanMode", "{'plan':'# Plan A'}")
            + result(2, 1)
            + call(3, "Write", "{'file_path':'/home/u/.claude/plans/x.md','content':'# Plan A'}")
            + result(4, 3)
            + call(5, "ExitPlanMode", "{}")
            + result(6, 5));

    try (Database db = Database.open(dir.resolve("home"))) {
      index(db, config, false);
      List<String> expected =
          List.of("t1|" + planFile + "|# Plan A", "t5|" + planFile + "|# Plan A");
      assertThat(plans(db)).isEqualTo(expected);

      // The file changes, then goes: the first content and the match are kept.
      Files.writeString(planFile, "# Plan B");
      index(db, config, true);
      assertThat(plans(db)).isEqualTo(expected);
      Files.delete(planFile);
      index(db, config, true);
      assertThat(plans(db)).isEqualTo(expected);
    }
  }

  private void index(Database db, Path config, boolean rebuild) throws IOException {
    ExtractContext ctx =
        ExtractContext.of(
                "/home/u",
                config.toString(),
                cwd -> cwd,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
            .withPlanFiles(PlanFileReader.read(config));
    Indexer.Report report =
        new Indexer(db, ExtractorRegistry.load(), ctx, 1).index(config, rebuild, line -> {});
    assertThat(report.errors()).isEmpty();
    assertThat(report.sessionsIndexed()).isEqualTo(1);
  }

  private static List<String> plans(Database db) throws SQLException {
    List<String> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT p.tool_use_id, p.plan_file, a.content FROM plan p"
                    + " LEFT JOIN plan_file_archive a ON a.session_id = p.session_id"
                    + " AND a.tool_use_id = p.tool_use_id ORDER BY p.tool_use_id")) {
      while (rs.next()) {
        out.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3));
      }
    }
    return out;
  }

  /** The entry {@code n}: an assistant call of {@code tool}; {@code input} uses single quotes. */
  private static String call(int n, String tool, String input) {
    return line(
        n,
        "assistant",
        "{'id':'m%d','role':'assistant','content':[{'type':'tool_use','id':'t%d','name':'%s','input':%s}]}"
            .formatted(n, n, tool, input));
  }

  /** The entry {@code n}: the OK result of the call of entry {@code of}. */
  private static String result(int n, int of) {
    return line(
        n,
        "user",
        "{'role':'user','content':[{'type':'tool_result','tool_use_id':'t%d','content':'ok'}]}"
            .formatted(of));
  }

  private static String line(int n, String type, String message) {
    String parent = n == 1 ? "null" : "'u" + (n - 1) + "'";
    String entry =
        "{'type':'%s','uuid':'u%d','parentUuid':%s,'sessionId':'s1','cwd':'/w','timestamp':'2026-01-01T10:00:0%d.000Z','message':%s}\n"
            .formatted(type, n, parent, n, message);
    return entry.replace('\'', '"');
  }
}
