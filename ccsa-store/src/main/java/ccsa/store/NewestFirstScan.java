package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import javax.sql.DataSource;

/**
 * The way to a page of hits for common words. The native index returns all the hits of a query,
 * which all have to be joined and sorted before the page is cut: seconds with millions of postings.
 * This reads the three tables newest first instead, matches their text as the index does, and stops
 * when the page is full.
 *
 * <p>It gives up after a bounded number of rows (rare words, words seldom found together), and the
 * index has to be used. Words found very often are the exception: reading every row is then cheaper
 * than the index, however deep the page or narrow the filter. Those rows are read on several
 * threads, in no order, and the hits sorted afterwards; with a project filter, only the rows of its
 * sessions.
 */
final class NewestFirstScan {

  /**
   * When to scan and when to give up.
   *
   * @param minPostings the fewest index entries every word of the query needs for a scan
   * @param maxRows the most rows read, unless the scan may read them all
   * @param maxChars the most characters of text read, unless the scan may read them all
   * @param rowsPerPosting the scan may read all rows when every word of the query has at least one
   *     index entry per this many rows; 0 for never
   */
  record Limits(int minPostings, int maxRows, long maxChars, int rowsPerPosting) {
    static final Limits DEFAULT = new Limits(20_000, 50_000, 64_000_000, 10);
  }

  /**
   * The characters that end a word in the native full-text index of H2 on a CLOB column: the
   * default punctuation of the index, the space and every control character.
   */
  private static final boolean[] DELIMITERS = delimiters();

  private static boolean[] delimiters() {
    boolean[] delimiters = new boolean[128];
    "+\"*%&/()=?'!,.;:-_#@|^~`{}[]<>\\".chars().forEach(c -> delimiters[c] = true);
    for (int c = 0; c <= ' '; c++) {
      delimiters[c] = true;
    }
    return delimiters;
  }

  private static boolean isDelimiter(char c) {
    return c < DELIMITERS.length && DELIMITERS[c];
  }

  private static final int BATCH = 500;

  /** The most threads that all the searches of the process use besides their own. */
  private static final int HELPERS =
      Math.max(1, Math.min(Database.POOL_SIZE - 4, Runtime.getRuntime().availableProcessors() - 1));

  private static final Semaphore SPARE = new Semaphore(HELPERS);

  /** The number of id ranges a table is cut into: more than the threads, as rows vary in size. */
  private static final int RANGES = 64;

  /**
   * The order of hits of the same instant, the same as the rest of the ORDER BY of {@link
   * SearchQuery}.
   */
  private static final Comparator<Match> TIES =
      Comparator.comparing(Match::sessionId)
          .thenComparing(Match::entryUuid, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(m -> m.kind().name())
          .thenComparingLong(Match::id);

  /** The order of all hits: newest first, rows without a timestamp last. */
  private static final Comparator<Match> NEWEST_FIRST =
      Comparator.<Match, Instant>comparing(
              m -> m.ts() == null ? null : m.ts().toInstant(),
              Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(TIES);

  /** A row read; a hit when it matches. */
  record Match(
      SearchQuery.Kind kind,
      long id,
      String sessionId,
      String agentId,
      String entryUuid,
      String toolUseId,
      OffsetDateTime ts,
      String text) {

    Match withText(String body) {
      return new Match(kind, id, sessionId, agentId, entryUuid, toolUseId, ts, body);
    }
  }

  /**
   * The hits of a page.
   *
   * @param matches the hits of the page
   * @param lastRow the total number of hits when this page reaches the end, else -1
   */
  record Result(List<Match> matches, long lastRow) {}

  private final DataSource dataSource;
  private final Connection c;
  private final SearchQuery.Request request;
  private final Set<String> words;
  private final String[] wanted;
  private final Limits limits;
  private final Map<String, Optional<String>> projects = new HashMap<>();
  private int rows;
  private long chars;
  private Boolean mayReadAll;
  private List<String> projectSessions;

  /** The hits of the instant being read, in no order yet. */
  private final List<Match> ties = new ArrayList<>();

  /** The hits of the page, without their text. */
  private final List<Match> page = new ArrayList<>();

  /** The number of hits put in order. */
  private long ordered;

  private NewestFirstScan(
      DataSource dataSource,
      Connection c,
      SearchQuery.Request request,
      Set<String> words,
      Limits limits) {
    this.dataSource = dataSource;
    this.c = c;
    this.request = request;
    this.words = words;
    this.wanted = words.toArray(String[]::new);
    this.limits = limits;
  }

  /** The requested page; empty when the scan is not worth it or cannot tell. */
  static Optional<Result> page(
      DataSource dataSource, Connection c, SearchQuery.Request request, Limits limits)
      throws SQLException {
    Set<String> words = words(request.q());
    // While the index is suspended, searches find nothing.
    if (words.isEmpty() || isSuspended(c) || !common(c, words, limits.minPostings())) {
      return Optional.empty();
    }
    return new NewestFirstScan(dataSource, c, request, words, limits).scan();
  }

  /** The words of a text, split and upper-cased as the index does. */
  static Set<String> words(String text) {
    Set<String> words = new HashSet<>();
    int start = 0;
    for (int i = 0; i <= text.length(); i++) {
      if (i == text.length() || isDelimiter(text.charAt(i))) {
        if (i > start) {
          words.add(text.substring(start, i).toUpperCase(Locale.ENGLISH));
        }
        start = i + 1;
      }
    }
    return words;
  }

  /**
   * Whether the text holds every one of the words, given as {@link #words} returns them. This is
   * {@code words(text).containsAll(...)} without its allocations: a full scan spends its time here.
   */
  static boolean holdsAll(String text, String[] wanted) {
    boolean[] found = new boolean[wanted.length];
    int missing = wanted.length;
    int start = 0;
    boolean ascii = true;
    for (int i = 0; i <= text.length() && missing > 0; i++) {
      char c = i == text.length() ? ' ' : text.charAt(i);
      if (!isDelimiter(c)) {
        ascii &= c < 128;
        continue;
      }
      if (i > start) {
        // Upper-casing other characters can change the length of the word.
        String other = ascii ? null : text.substring(start, i).toUpperCase(Locale.ENGLISH);
        for (int w = 0; w < wanted.length; w++) {
          if (!found[w]
              && (other == null
                  ? wanted[w].length() == i - start
                      && text.regionMatches(true, start, wanted[w], 0, i - start)
                  : wanted[w].equals(other))) {
            found[w] = true;
            missing--;
          }
        }
      }
      start = i + 1;
      ascii = true;
    }
    return missing == 0;
  }

  private static boolean isSuspended(Connection c) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_setting WHERE name = ?")) {
      ps.setString(1, FullTextIndex.SETTING);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    }
  }

  private static boolean common(Connection c, Set<String> words, long minPostings)
      throws SQLException {
    if (minPostings <= 0) {
      return true;
    }
    // Stops counting at the threshold.
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT COUNT(*) FROM (SELECT 1 FROM FT.WORDS w JOIN FT.MAP m ON m.wordid = w.id"
                + " WHERE w.name = ? FETCH FIRST ? ROWS ONLY)")) {
      for (String word : words) {
        ps.setString(1, word);
        ps.setLong(2, minPostings);
        try (ResultSet rs = ps.executeQuery()) {
          rs.next();
          if (rs.getLong(1) < minPostings) {
            return false;
          }
        }
      }
    }
    return true;
  }

  /** Whether the words are found so often that reading every row beats the index. */
  private boolean mayReadAll() throws SQLException {
    if (mayReadAll == null) {
      mayReadAll =
          limits.rowsPerPosting() > 0
              && common(
                  c, words, Math.max(limits.minPostings(), tableRows() / limits.rowsPerPosting()));
    }
    return mayReadAll;
  }

  private long tableRows() throws SQLException {
    long total = 0;
    for (SearchQuery.Kind kind : SearchQuery.Kind.values()) {
      try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + kind.table);
          ResultSet rs = ps.executeQuery()) {
        rs.next();
        total += rs.getLong(1);
      }
    }
    return total;
  }

  /** Merges the three tables newest first until the page and a further hit are certain. */
  private Optional<Result> scan() throws SQLException {
    long end = request.offset() + request.limit();
    if (request.project() != null && projectSessions().isEmpty()) {
      return Optional.of(new Result(List.of(), 0));
    }
    // A page that the bounded scan cannot reach.
    if (end >= limits.maxRows()) {
      return mayReadAll() ? Optional.of(readAll()) : Optional.empty();
    }
    List<Cursor> cursors = new ArrayList<>();
    for (SearchQuery.Kind kind : SearchQuery.Kind.values()) {
      cursors.add(new Cursor(kind));
    }
    OffsetDateTime instant = null;
    while (true) {
      Cursor newest = null;
      Match head = null;
      for (Cursor cursor : cursors) {
        Match next = cursor.peek();
        if (next != null && (head == null || isNewer(next.ts(), head.ts()))) {
          newest = cursor;
          head = next;
        }
      }
      // Rows of the same instant as the last hit can still sort before it.
      if (head == null || !Objects.equals(instant, head.ts())) {
        order();
        if (head == null) {
          return result(ordered > end ? -1 : ordered);
        }
        if (ordered > end) {
          return result(-1);
        }
      }
      if (rows >= limits.maxRows() || chars >= limits.maxChars()) {
        return mayReadAll() ? Optional.of(readAll()) : Optional.empty();
      }
      newest.batch.poll();
      rows++;
      instant = head.ts();
      if (head.text() != null) {
        chars += head.text().length();
        if (matches(head)) {
          ties.add(head.withText(null));
        }
      }
    }
  }

  /** Newest first, rows without a timestamp last. */
  private static boolean isNewer(OffsetDateTime a, OffsetDateTime b) {
    return a != null && (b == null || a.isAfter(b));
  }

  /** Sorts the hits of one instant and keeps those that fall in the page. */
  private void order() {
    ties.sort(TIES);
    for (Match match : ties) {
      if (ordered >= request.offset() && page.size() < request.limit()) {
        page.add(match);
      }
      ordered++;
    }
    ties.clear();
  }

  private Optional<Result> result(long lastRow) throws SQLException {
    return Optional.of(withTexts(page, lastRow));
  }

  private Result withTexts(List<Match> found, long lastRow) throws SQLException {
    List<Match> matches = new ArrayList<>();
    for (Match match : found) {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT " + match.kind().column + " FROM " + match.kind().table + " WHERE id = ?")) {
        ps.setLong(1, match.id());
        try (ResultSet rs = ps.executeQuery()) {
          matches.add(match.withText(rs.next() ? rs.getString(1) : null));
        }
      }
    }
    return new Result(matches, lastRow);
  }

  /** A part of a table: a condition and its parameters. */
  private record Part(SearchQuery.Kind kind, String where, List<Object> args) {}

  /** The page, after reading every row that passes the filters. */
  private Result readAll() throws SQLException {
    Queue<Part> parts = new ConcurrentLinkedQueue<>(parts());
    List<Match> hits = Collections.synchronizedList(new ArrayList<>());
    int helpers = 0;
    while (helpers < HELPERS && SPARE.tryAcquire()) {
      helpers++;
    }
    // This thread reads too, so a search goes on when other searches hold all the helpers.
    try (ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, helpers))) {
      List<Future<?>> others = new ArrayList<>();
      for (int i = 0; i < helpers; i++) {
        others.add(
            executor.submit(
                () -> {
                  try (Connection own = dataSource.getConnection()) {
                    read(own, parts, hits);
                  }
                  return null;
                }));
      }
      read(c, parts, hits);
      for (Future<?> other : others) {
        other.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while searching", e);
    } catch (ExecutionException e) {
      throw new SQLException("cannot read the rows to search", e.getCause());
    } finally {
      SPARE.release(helpers);
    }
    hits.sort(NEWEST_FIRST);
    int first = (int) Math.min(request.offset(), hits.size());
    int end = (int) Math.min(request.offset() + request.limit(), hits.size());
    return withTexts(hits.subList(first, end), end < hits.size() ? -1 : hits.size());
  }

  /** The tables cut by id, or by session with a project filter. */
  private List<Part> parts() throws SQLException {
    List<Part> parts = new ArrayList<>();
    for (SearchQuery.Kind kind : SearchQuery.Kind.values()) {
      if (request.project() != null) {
        for (String session : projectSessions()) {
          parts.add(new Part(kind, "session_id = ?", List.of(session)));
        }
        continue;
      }
      try (PreparedStatement ps = c.prepareStatement("SELECT MIN(id), MAX(id) FROM " + kind.table);
          ResultSet rs = ps.executeQuery()) {
        rs.next();
        long min = rs.getLong(1);
        if (rs.wasNull()) {
          continue;
        }
        long max = rs.getLong(2);
        long size = (max - min) / RANGES + 1;
        for (long id = min; id <= max; id += size) {
          parts.add(new Part(kind, "id >= ? AND id < ?", List.of(id, id + size)));
        }
      }
    }
    return parts;
  }

  /** Adds the hits of the parts still to be read, without their text. */
  private void read(Connection connection, Queue<Part> parts, List<Match> hits)
      throws SQLException {
    // The date range is checked here: in SQL, it could make H2 read by the timestamp index.
    Instant from = request.from() == null ? null : start(request.from()).toInstant();
    Instant to = request.to() == null ? null : start(request.to().plusDays(1)).toInstant();
    for (Part part = parts.poll(); part != null; part = parts.poll()) {
      try (PreparedStatement ps =
          connection.prepareStatement(select(part.kind()) + " WHERE " + part.where())) {
        for (int i = 0; i < part.args().size(); i++) {
          ps.setObject(i + 1, part.args().get(i));
        }
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            Match row = match(part.kind(), rs);
            if (isWithin(row.ts(), from, to)
                && row.text() != null
                && holdsAll(row.text(), wanted)) {
              hits.add(row.withText(null));
            }
          }
        }
      }
    }
  }

  /** Whether a timestamp is from {@code from} on and before {@code to}, where these are set. */
  private static boolean isWithin(OffsetDateTime ts, Instant from, Instant to) {
    if (ts == null) {
      return from == null && to == null;
    }
    Instant instant = ts.toInstant();
    return (from == null || !instant.isBefore(from)) && (to == null || instant.isBefore(to));
  }

  private List<String> projectSessions() throws SQLException {
    if (projectSessions == null) {
      projectSessions = new ArrayList<>();
      try (PreparedStatement ps =
          c.prepareStatement("SELECT session_id FROM session WHERE project = ?")) {
        ps.setString(1, request.project());
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            projectSessions.add(rs.getString(1));
          }
        }
      }
    }
    return projectSessions;
  }

  private static OffsetDateTime start(LocalDate day) {
    return day.atStartOfDay().atOffset(ZoneOffset.UTC);
  }

  private static String select(SearchQuery.Kind kind) {
    return "SELECT id, session_id, agent_id, entry_uuid, "
        + (kind == SearchQuery.Kind.COMMAND ? "tool_use_id" : "CAST(NULL AS VARCHAR)")
        + " AS tool_use_id, ts, "
        + kind.column
        + " AS body FROM "
        + kind.table;
  }

  private static Match match(SearchQuery.Kind kind, ResultSet rs) throws SQLException {
    return new Match(
        kind,
        rs.getLong("id"),
        rs.getString("session_id"),
        rs.getString("agent_id"),
        rs.getString("entry_uuid"),
        rs.getString("tool_use_id"),
        rs.getObject("ts", OffsetDateTime.class),
        rs.getString("body"));
  }

  private boolean matches(Match row) throws SQLException {
    if (!holdsAll(row.text(), wanted)) {
      return false;
    }
    return request.project() == null || Objects.equals(request.project(), project(row.sessionId()));
  }

  private String project(String sessionId) throws SQLException {
    Optional<String> known = projects.get(sessionId);
    if (known == null) {
      try (PreparedStatement ps =
          c.prepareStatement("SELECT project FROM session WHERE session_id = ?")) {
        ps.setString(1, sessionId);
        try (ResultSet rs = ps.executeQuery()) {
          known = Optional.ofNullable(rs.next() ? rs.getString(1) : null);
        }
      }
      projects.put(sessionId, known);
    }
    return known.orElse(null);
  }

  /**
   * The rows of one table in the date range, newest first, read in batches. Without a date range,
   * the rows without a timestamp follow.
   */
  private final class Cursor {
    private final SearchQuery.Kind kind;
    private final ArrayDeque<Match> batch = new ArrayDeque<>();
    private OffsetDateTime before;
    private boolean undated;
    private long afterId = Long.MIN_VALUE;
    private boolean done;

    Cursor(SearchQuery.Kind kind) {
      this.kind = kind;
      before =
          request.to() == null
              ? OffsetDateTime.of(9999, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)
              : start(request.to().plusDays(1));
    }

    Match peek() throws SQLException {
      while (batch.isEmpty() && !done) {
        read();
      }
      return batch.peek();
    }

    private void read() throws SQLException {
      String select = select(kind);
      String sql =
          undated
              ? select
                  + " WHERE ts IS NULL AND id > ? ORDER BY id FETCH FIRST "
                  + BATCH
                  + " ROWS ONLY"
              : select
                  + " WHERE ts < ?"
                  + (request.from() == null ? "" : " AND ts >= ?")
                  // With ties, so that the next batch can start strictly before the last row.
                  + " ORDER BY ts DESC NULLS LAST FETCH FIRST "
                  + BATCH
                  + " ROWS WITH TIES";
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        if (undated) {
          ps.setLong(1, afterId);
        } else {
          ps.setObject(1, before);
          if (request.from() != null) {
            ps.setObject(2, start(request.from()));
          }
        }
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            Match row = match(kind, rs);
            if (undated) {
              afterId = row.id();
            } else {
              before = row.ts();
            }
            batch.add(row);
          }
        }
      }
      if (batch.size() < BATCH) {
        if (!undated && request.from() == null && request.to() == null) {
          undated = true;
        } else {
          done = true;
        }
      }
    }
  }
}
