package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.pattern.PatternSet;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchQueryTest {

  @TempDir Path dir;

  /** A prompt, a reply with thinking and text, and a Bash call. */
  private Session session(String id, String word) throws IOException {
    String jsonl =
        """
        {"type":"user","uuid":"%1$s-u1","sessionId":"%1$s","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","message":{"role":"user","content":"please find the %2$s"}}
        {"type":"assistant","uuid":"%1$s-a1","parentUuid":"%1$s-u1","sessionId":"%1$s","timestamp":"2026-01-02T10:00:01Z","message":{"role":"assistant","id":"%1$s-m1","content":[{"type":"thinking","thinking":"secretthought"}]}}
        {"type":"assistant","uuid":"%1$s-a2","parentUuid":"%1$s-a1","sessionId":"%1$s","timestamp":"2026-01-02T10:00:02Z","message":{"role":"assistant","id":"%1$s-m1","content":[{"type":"text","text":"Looking for the %2$s now"}]}}
        {"type":"assistant","uuid":"%1$s-a3","parentUuid":"%1$s-a2","sessionId":"%1$s","timestamp":"2026-01-03T10:00:03Z","message":{"role":"assistant","id":"%1$s-m2","content":[{"type":"tool_use","id":"%1$s-t1","name":"Bash","input":{"command":"grep -r %2$s src"}}]}}
        """
            .formatted(id, word);
    Path file = dir.resolve(id + ".jsonl");
    Files.writeString(file, jsonl);
    return SessionAssembler.assemble(id, List.of(SourceFile.read(file)));
  }

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private static SearchQuery.Page search(Database db, String q) {
    return new SearchQuery(db).search(new SearchQuery.Request(q, null, null, null, 0, 100));
  }

  @Test
  void findsEveryKindAndReingestDoesNotDuplicateHits() throws Exception {
    Session session = session("s1", "zebra");
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter writer = new IngestWriter(db);
      writer.ingest(session, ExtractorRegistry.load(), context(), List.of());
      writer.ingest(session, ExtractorRegistry.load(), context(), List.of());

      SearchQuery.Page page = search(db, "ZEBRA");
      assertThat(page.lastRow()).isEqualTo(3);
      // Newest first.
      assertThat(page.hits())
          .extracting(SearchQuery.Hit::kind, SearchQuery.Hit::entryUuid)
          .containsExactly(
              tuple(SearchQuery.Kind.COMMAND, "s1-a3"),
              tuple(SearchQuery.Kind.ASSISTANT, "s1-a2"),
              tuple(SearchQuery.Kind.PROMPT, "s1-u1"));
      assertThat(page.hits().get(0).toolUseId()).isEqualTo("s1-t1");
      assertThat(search(db, "find zebra").hits()).hasSize(1);
      assertThat(search(db, "secretthought").hits()).isEmpty();
      assertThat(search(db, " -- ").hits()).isEmpty();
    }
  }

  @Test
  void pagesAndFiltersByDateAndProject() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      new IngestWriter(db)
          .ingest(session("s1", "zebra"), ExtractorRegistry.load(), context(), List.of());
      SearchQuery query = new SearchQuery(db);
      LocalDate day = LocalDate.parse("2026-01-02");

      SearchQuery.Page first =
          query.search(new SearchQuery.Request("zebra", null, null, null, 0, 2));
      assertThat(first.hits()).hasSize(2);
      assertThat(first.lastRow()).isEqualTo(-1);
      assertThat(query.search(new SearchQuery.Request("zebra", null, null, null, 2, 2)).lastRow())
          .isEqualTo(3);
      assertThat(query.search(new SearchQuery.Request("zebra", null, null, null, 9, 2)).lastRow())
          .isEqualTo(3);
      assertThat(query.search(new SearchQuery.Request("zebra", null, day, day, 0, 9)).hits())
          .extracting(SearchQuery.Hit::kind)
          .containsExactly(SearchQuery.Kind.ASSISTANT);
      assertThat(query.search(new SearchQuery.Request("zebra", "other", null, null, 0, 9)).hits())
          .isEmpty();
    }
  }

  @Test
  void indexSurvivesAReopenAndARolledBackWrite() throws Exception {
    Path home = dir.resolve("home");
    ExtractorRegistry registry = ExtractorRegistry.load();
    try (Database db = Database.open(home)) {
      new IngestWriter(db).ingest(session("s1", "zebra"), registry, context(), List.of());
    }
    try (Database db = Database.open(home)) {
      IngestWriter writer = new IngestWriter(db);
      IngestWriter.PreparedSession good = prepared(session("s2", "okapi"), registry);
      IngestWriter.PreparedSession bad = prepared(session("s3", "gnu"), registry);
      Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>(bad.rows());
      rows.put("prompt", List.of(new LinkedHashMap<>(Map.of("no_such_column", 1))));
      IngestWriter.PreparedSession broken =
          new IngestWriter.PreparedSession(
              bad.session(), rows, List.of(), PatternSet.EMPTY, false, false, Map.of());
      // "okapi" enters the index, then the transaction is rolled back.
      assertThatThrownBy(() -> writer.writeBatch(List.of(good, broken)))
          .isInstanceOf(RuntimeException.class);
      assertThat(search(db, "okapi").hits()).isEmpty();

      writer.ingest(session("s2", "okapi"), registry, context(), List.of());

      assertThat(search(db, "okapi").hits()).hasSize(3);
      assertThat(search(db, "zebra").hits()).hasSize(3);
      assertThat(search(db, "please").hits()).hasSize(2);
    }
  }

  @Test
  void bulkRunsBuildTheIndexAtTheEndAndAKilledOneIsRepaired() throws Exception {
    Path config = dir.resolve("config");
    Path project = Files.createDirectories(config.resolve("projects").resolve("-work-demo"));
    session("s1", "zebra");
    Files.copy(dir.resolve("s1.jsonl"), project.resolve("s1.jsonl"));
    try (Database db = Database.open(dir.resolve("home"))) {
      Indexer indexer = new Indexer(db, ExtractorRegistry.load(), context());

      indexer.index(config, false, line -> {});
      assertThat(search(db, "zebra").hits()).hasSize(3);
      indexer.index(config, true, line -> {});
      assertThat(search(db, "zebra").hits()).hasSize(3);

      // As a run killed during a bulk load leaves it: suspended, with rows not indexed.
      FullTextIndex.suspendIf(db, true);
      session("s2", "okapi");
      Files.copy(dir.resolve("s2.jsonl"), project.resolve("s2.jsonl"));
      assertThat(search(db, "zebra").hits()).isEmpty();

      indexer.index(config, false, line -> {});

      assertThat(FullTextIndex.isSuspended(db)).isFalse();
      assertThat(search(db, "zebra").hits()).hasSize(3);
      assertThat(search(db, "okapi").hits()).hasSize(3);

      // The triggers are back: a later write is searchable at once.
      new IngestWriter(db)
          .ingest(session("s3", "gnu"), ExtractorRegistry.load(), context(), List.of());
      assertThat(search(db, "gnu").hits()).hasSize(3);
    }
  }

  /** Scans whatever the number of postings. */
  private static final NewestFirstScan.Limits SCAN =
      new NewestFirstScan.Limits(0, 10_000, 1_000_000, 0);

  @Test
  void theScanGivesThePagesOfTheIndex() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter writer = new IngestWriter(db);
      // The same timestamps in every session, so the pages cut through ties.
      for (String id : List.of("s2", "s1", "s3")) {
        writer.ingest(session(id, "zebra"), ExtractorRegistry.load(), context(), List.of());
      }
      // Rows without a timestamp come after all others.
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.executeUpdate("UPDATE prompt SET ts = NULL WHERE session_id <> 's3'");
        st.executeUpdate("UPDATE bash_cmd SET ts = NULL WHERE session_id = 's1'");
      }
      // No row may be read: the index answers.
      SearchQuery index = new SearchQuery(db, new NewestFirstScan.Limits(0, 0, 0, 0));
      SearchQuery scan = new SearchQuery(db, SCAN);
      LocalDate day = LocalDate.parse("2026-01-02");
      String project = index.search(request("zebra", null, null, 0, 1)).hits().get(0).project();

      for (String q : List.of("zebra", "find the ZEBRA")) {
        for (String p : Arrays.asList(null, project)) {
          for (LocalDate d : Arrays.asList(null, day)) {
            for (int offset = 0; offset < 10; offset++) {
              SearchQuery.Request r = request(q, p, d, offset, 2);
              assertThat(scan.search(r)).as("%s", r).isEqualTo(index.search(r));
            }
          }
        }
      }
      try (Connection c = db.dataSource().getConnection()) {
        SearchQuery.Request first = request("zebra", null, null, 0, 2);
        assertThat(NewestFirstScan.page(db.dataSource(), c, first, SCAN)).isPresent();
        // Too few postings.
        assertThat(NewestFirstScan.page(db.dataSource(), c, first, NewestFirstScan.Limits.DEFAULT))
            .isEmpty();
        // The last page gives the total.
        assertThat(
                NewestFirstScan.page(db.dataSource(), c, request("zebra", null, null, 8, 2), SCAN))
            .get()
            .extracting(NewestFirstScan.Result::lastRow)
            .isEqualTo(9L);

        // The prompts are out of reach of three rows.
        SearchQuery.Request prompts = request("find the zebra", null, null, 0, 2);
        assertThat(
                NewestFirstScan.page(
                    db.dataSource(), c, prompts, new NewestFirstScan.Limits(0, 3, 1_000_000, 0)))
            .isEmpty();
        // Unless the words are common enough to read every row. The rarest, "find", is in 3 of
        // the 9 rows.
        assertThat(
                NewestFirstScan.page(
                    db.dataSource(), c, prompts, new NewestFirstScan.Limits(0, 3, 1_000_000, 3)))
            .isPresent();
        assertThat(
                NewestFirstScan.page(
                    db.dataSource(), c, prompts, new NewestFirstScan.Limits(0, 3, 1_000_000, 2)))
            .isEmpty();
      }
    }
  }

  @Test
  void readingEveryRowGivesThePagesOfTheIndex() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      IngestWriter writer = new IngestWriter(db);
      for (String id : List.of("s2", "s1", "s3")) {
        writer.ingest(session(id, "zebra"), ExtractorRegistry.load(), context(), List.of());
      }
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        st.executeUpdate("UPDATE prompt SET ts = NULL WHERE session_id <> 's3'");
        st.executeUpdate("UPDATE session SET project = 'alone' WHERE session_id = 's2'");
      }
      SearchQuery index = new SearchQuery(db, new NewestFirstScan.Limits(0, 0, 0, 0));
      // No row may be read in order, but the words are common enough to read them all.
      NewestFirstScan.Limits limits = new NewestFirstScan.Limits(0, 0, 0, 100);
      SearchQuery all = new SearchQuery(db, limits);
      LocalDate day = LocalDate.parse("2026-01-02");

      for (String p : Arrays.asList(null, "alone", "none")) {
        for (LocalDate d : Arrays.asList(null, day)) {
          for (int offset = 0; offset < 11; offset++) {
            SearchQuery.Request r = request("zebra", p, d, offset, 2);
            assertThat(all.search(r)).as("%s", r).isEqualTo(index.search(r));
            try (Connection c = db.dataSource().getConnection()) {
              assertThat(NewestFirstScan.page(db.dataSource(), c, r, limits)).isPresent();
            }
          }
        }
      }
      assertThat(all.search(request("zebra", "alone", null, 0, 9)).hits()).hasSize(3);
    }
  }

  /** The scan splits text into words itself; it has to split where the index does. */
  @Test
  void theScanSplitsWordsAsTheIndexDoes() throws Exception {
    String[][] tables = {{"prompt", "text"}, {"assistant_text", "text"}, {"bash_cmd", "command"}};
    try (Database db = Database.open(dir.resolve("home"))) {
      new IngestWriter(db)
          .ingest(session("s1", "zebra"), ExtractorRegistry.load(), context(), List.of());
      List<String> differing = new ArrayList<>();
      try (Connection c = db.dataSource().getConnection();
          Statement st = c.createStatement()) {
        for (String[] t : tables) {
          String indexedWords =
              "SELECT w.name FROM FT.MAP m JOIN FT.WORDS w ON w.id = m.wordid"
                  + " JOIN FT.ROWS r ON r.id = m.rowid JOIN FT.INDEXES i ON i.id = r.indexid"
                  + " WHERE i.\"TABLE\" = '"
                  + t[0].toUpperCase(Locale.ROOT)
                  + "'";
          try (PreparedStatement update =
              c.prepareStatement("UPDATE " + t[0] + " SET " + t[1] + " = ?")) {
            for (char ch = 1; ch < 0x2100; ch++) {
              String text = "qqa" + ch + "qqb";
              update.setString(1, text);
              update.executeUpdate();
              Set<String> indexed = new HashSet<>();
              try (ResultSet rs = st.executeQuery(indexedWords)) {
                while (rs.next()) {
                  indexed.add(rs.getString(1));
                }
              }
              if (!indexed.equals(NewestFirstScan.words(text))) {
                differing.add(t[0] + " U+" + Integer.toHexString(ch) + " " + indexed);
              }
            }
          }
        }
      }
      assertThat(differing).isEmpty();
    }
  }

  /** The allocation-free match agrees with the word sets. */
  @Test
  void theScanMatchesWholeWordsInAnyCase() {
    List<String> texts =
        List.of(
            "", "-- ", "Zebra", "a zebra, a GNU.", "zebras gnu", "Straße ǅ é zebra", "gnu_zebra");
    for (String q : List.of("zebra", "gnu ZEBRA", "STRASSE", "straße", "ǆ É", "zebr", "a")) {
      Set<String> wanted = NewestFirstScan.words(q);
      for (String text : texts) {
        assertThat(NewestFirstScan.holdsAll(text, wanted.toArray(String[]::new)))
            .as("%s in %s", q, text)
            .isEqualTo(NewestFirstScan.words(text).containsAll(wanted));
      }
    }
  }

  private static SearchQuery.Request request(
      String q, String project, LocalDate day, long offset, int limit) {
    return new SearchQuery.Request(q, project, day, day, offset, limit);
  }

  private IngestWriter.PreparedSession prepared(Session session, ExtractorRegistry registry) {
    return new IngestWriter.PreparedSession(
        session,
        IngestWriter.extractRows(session, registry, context()),
        List.of(),
        PatternSet.EMPTY,
        false,
        false,
        Map.of());
  }
}
