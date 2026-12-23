package ccsa.bench.perf;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Archive;
import ccsa.store.Database;
import ccsa.store.Indexer;
import ccsa.store.SearchQuery;
import java.io.IOException;
import java.lang.management.ManagementFactory;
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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Opt-in measurement of the V15 full-text index (gate G3): a first index of a config directory, in
 * process, then the size of the index and the latency of searches. It prints aggregates and errors
 * only, not the text of the sessions.
 *
 * <pre>
 * ./mvnw -pl ccsa-bench -am test -Dtest=FullTextCostTest -Dsurefire.failIfNoSpecifiedTests=false \
 *     -DargLine=-Xmx1g -Dccsa.ftbench=true -Dccsa.ftbench.config=DIR -Dccsa.ftbench.work=DIR
 * </pre>
 *
 * <p>{@code config} is generated with {@link CorpusGenerator} (seed 42; {@code ccsa.ftbench.size},
 * default 5GB, and {@code ccsa.ftbench.toolCalls}, default 1000000) when it holds no {@code
 * projects/}. {@code work} receives the database and the archive; its {@code home} subdirectory is
 * deleted first, unless {@code -Dccsa.ftbench.reuse=true} asks to search the database of an earlier
 * run again.
 */
@EnabledIfSystemProperty(named = "ccsa.ftbench", matches = "true")
class FullTextCostTest {

  private static final String[][] TABLES = {
    {"PROMPT", "TEXT"}, {"ASSISTANT_TEXT", "TEXT"}, {"BASH_CMD", "COMMAND"}
  };
  private static final int SEARCH_ITERATIONS = 5;

  @Test
  void measure() throws Exception {
    Path config = Path.of(System.getProperty("ccsa.ftbench.config")).toAbsolutePath();
    Path work = Path.of(System.getProperty("ccsa.ftbench.work")).toAbsolutePath();
    Path home = work.resolve("home");
    if (!Files.isDirectory(config.resolve("projects"))) {
      CorpusGenerator.generate(
          config,
          new CorpusGenerator.Spec(
              PerfMain.parseSize(System.getProperty("ccsa.ftbench.size", "5GB")),
              Long.getLong("ccsa.ftbench.toolCalls", 1_000_000),
              42));
    }
    if (!Boolean.getBoolean("ccsa.ftbench.reuse") || !Files.isDirectory(home.resolve("db"))) {
      index(config, home);
    }

    try (Database db = Database.open(home)) {
      search(db);
    }
  }

  private static void index(Path config, Path home) throws Exception {
    Dirs.delete(home);
    Files.createDirectories(home);

    try (Database db = Database.open(home)) {
      ExtractContext ctx =
          ExtractContext.of(
              System.getProperty("user.home"),
              config.toString(),
              new FileSystemRepoRootResolver(),
              Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
      Indexer indexer =
          new Indexer(
              db,
              ExtractorRegistry.load(),
              ctx,
              Runtime.getRuntime().availableProcessors(),
              new Archive(home.resolve("archive")));
      long start = System.nanoTime();
      Indexer.Report r = indexer.index(config, false, line -> {});
      report(
          "index: %.1f s, %d sessions, %d failed, retained heap %d MB",
          seconds(start), r.sessionsIndexed(), r.sessionsFailed(), usedHeapMb());
      // Cut short: a database error can quote the row it failed on.
      r.errors().forEach(e -> report("error: %.200s", e));
      for (String[] t : TABLES) {
        report(
            "text: %s %d rows, %d chars",
            t[0],
            number(db, "SELECT COUNT(*) FROM " + t[0]),
            number(db, "SELECT COALESCE(SUM(LENGTH(" + t[1] + ")), 0) FROM " + t[0]));
      }
    }
    compact(home);
  }

  /** Latency on the most common words, the worst case for an unranked index. */
  private static void search(Database db) throws SQLException {
    SearchQuery query = new SearchQuery(db);
    long before = usedHeapMb();
    long start = System.nanoTime();
    query.search(new SearchQuery.Request("zzqxnomatch", null, null, null, 0, 100));
    report(
        "first search (no match): %.0f ms, heap %d -> %d MB",
        1000 * seconds(start), before, usedHeapMb());
    report(
        "index: %d words, %d postings",
        number(db, "SELECT COUNT(*) FROM FT.WORDS"), number(db, "SELECT COUNT(*) FROM FT.MAP"));

    List<String> words = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT w.name FROM FT.WORDS w JOIN (SELECT wordid, COUNT(*) n FROM FT.MAP"
                    + " GROUP BY wordid ORDER BY n DESC LIMIT 3) m ON w.id = m.wordid"
                    + " ORDER BY m.n DESC")) {
      while (rs.next()) {
        words.add(rs.getString(1));
      }
    }
    List<String> queries = new ArrayList<>(words);
    queries.add(String.join(" ", words.subList(0, Math.min(2, words.size()))));
    for (int i = 0; i < queries.size(); i++) {
      double[] ms = new double[SEARCH_ITERATIONS];
      int hits = 0;
      for (int n = 0; n < SEARCH_ITERATIONS; n++) {
        start = System.nanoTime();
        // Another offset each time: H2 reuses the result of an identical query.
        hits =
            query
                .search(new SearchQuery.Request(queries.get(i), null, null, null, n, 100))
                .hits()
                .size();
        ms[n] = 1000 * seconds(start);
      }
      Arrays.sort(ms);
      report(
          "search %s: median %.0f ms, max %.0f ms, %d hits in the page",
          i < words.size() ? "common word " + (i + 1) : "two common words",
          ms[SEARCH_ITERATIONS / 2],
          ms[SEARCH_ITERATIONS - 1],
          hits);
    }
    fallbacks(db, query, words.get(0));
  }

  /** The searches that the newest rows alone cannot answer. */
  private static void fallbacks(Database db, SearchQuery query, String word) throws SQLException {
    String pair = seldomTogether(db);
    long total =
        query.search(new SearchQuery.Request(word, null, null, null, 1L << 40, 100)).lastRow();
    String project;
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT project FROM session GROUP BY project ORDER BY COUNT(*), project LIMIT 1")) {
      rs.next();
      project = rs.getString(1);
    }
    report("common word 1: %d hits", total);
    time(query, "words seldom together", new SearchQuery.Request(pair, null, null, null, 0, 100));
    time(query, "one project", new SearchQuery.Request(word, project, null, null, 0, 100));
    time(query, "project, no hit", new SearchQuery.Request(word, "none", null, null, 0, 100));
    time(query, "deep page", new SearchQuery.Request(word, null, null, null, total / 2, 100));
    time(query, "last page", new SearchQuery.Request(word, null, null, null, total - 50, 100));
    midWord(db, query);
  }

  /** A word found in about 1 row of 6: not common enough to be in nearly every page. */
  private static void midWord(Database db, SearchQuery query) throws SQLException {
    long rows = 0;
    for (String[] t : TABLES) {
      rows += number(db, "SELECT COUNT(*) FROM " + t[0]);
    }
    String word;
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT w.name, m.n FROM FT.WORDS w JOIN (SELECT wordid, COUNT(*) n FROM FT.MAP"
                    + " GROUP BY wordid) m ON w.id = m.wordid ORDER BY ABS(m.n - "
                    + rows / 6
                    + ") LIMIT 1")) {
      rs.next();
      word = rs.getString(1);
      report("mid word: %d postings, %d rows", rs.getLong(2), rows);
    }
    long total =
        query.search(new SearchQuery.Request(word, null, null, null, 1L << 40, 100)).lastRow();
    report("mid word: %d hits", total);
    time(query, "mid word, first page", new SearchQuery.Request(word, null, null, null, 0, 100));
    time(
        query,
        "mid word, last page",
        new SearchQuery.Request(word, null, null, null, total - 50, 100));
  }

  private static void time(SearchQuery query, String name, SearchQuery.Request r) {
    double[] ms = new double[SEARCH_ITERATIONS];
    SearchQuery.Page page = null;
    for (int n = 0; n < SEARCH_ITERATIONS; n++) {
      long start = System.nanoTime();
      // Another limit each time: H2 reuses the result of an identical query.
      page =
          query.search(
              new SearchQuery.Request(
                  r.q(), r.project(), r.from(), r.to(), r.offset(), r.limit() + n));
      ms[n] = 1000 * seconds(start);
    }
    Arrays.sort(ms);
    report(
        "search %s: median %.0f ms, max %.0f ms, %d hits in the page, last row %d",
        name,
        ms[SEARCH_ITERATIONS / 2],
        ms[SEARCH_ITERATIONS - 1],
        page.hits().size(),
        page.lastRow());
  }

  /** Of the 12 most common words, the two found in the same row the least often. */
  private static String seldomTogether(Database db) throws SQLException {
    List<long[]> ids = new ArrayList<>();
    List<String> names = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement()) {
      try (ResultSet rs =
          st.executeQuery(
              "SELECT w.id, w.name, m.n FROM FT.WORDS w JOIN (SELECT wordid, COUNT(*) n FROM FT.MAP"
                  + " GROUP BY wordid ORDER BY n DESC LIMIT 12) m ON w.id = m.wordid"
                  + " ORDER BY m.n DESC")) {
        while (rs.next()) {
          ids.add(new long[] {rs.getLong(1), rs.getLong(3)});
          names.add(rs.getString(2));
        }
      }
      String best = null;
      long fewest = Long.MAX_VALUE;
      long rarer = 0;
      for (int i = 0; i < ids.size(); i++) {
        for (int j = i + 1; j < ids.size(); j++) {
          try (ResultSet rs =
              st.executeQuery(
                  "SELECT COUNT(*) FROM (SELECT rowid FROM FT.MAP WHERE wordid = "
                      + ids.get(i)[0]
                      + " INTERSECT SELECT rowid FROM FT.MAP WHERE wordid = "
                      + ids.get(j)[0]
                      + ")")) {
            rs.next();
            if (rs.getLong(1) < fewest) {
              fewest = rs.getLong(1);
              rarer = ids.get(j)[1];
              best = names.get(i) + " " + names.get(j);
            }
          }
        }
      }
      report("seldom together: %d rows hold both, the rarer word is in %d", fewest, rarer);
      return best;
    }
  }

  private static void compact(Path home)
      throws SQLException, Database.DatabaseInUseException, IOException {
    long start = System.nanoTime();
    Database.compact(home);
    report("compact: %.1f s, database %d bytes", seconds(start), Dirs.size(home.resolve("db")));
  }

  private static long number(Database db, String sql) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static long usedHeapMb() {
    System.gc();
    return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 20;
  }

  private static double seconds(long since) {
    return (System.nanoTime() - since) / 1e9;
  }

  private static void report(String format, Object... args) {
    System.out.println("FTBENCH " + String.format(Locale.ROOT, format, args));
  }
}
