package ccsa.store;

import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternMatcher;
import ccsa.core.pattern.PatternSet;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.LongConsumer;
import java.util.stream.LongStream;

/**
 * Materialized pattern classification (E17): the {@code pattern} rows, {@code tool_call_match}, the
 * re-match of ONE changed pattern over stored tool calls, and {@code pattern_stat_day}.
 *
 * <p>Calls are classified from what the database stores: tool name, input JSON and outcome. The
 * result body is not stored, so a pattern that tests the tool output sees no output here; the same
 * rule applies at ingest and in a re-match, so the two always agree. Calls that no pattern matches
 * have no {@code tool_call_match} row (the implicit "(unclassified)" bucket).
 */
public final class PatternStore {

  /** Tool calls read per batch by {@link #rematch}. */
  static final int REMATCH_BATCH = 5000;

  private static final ObjectMapper JSON = new ObjectMapper();

  private PatternStore() {}

  /** The outcome of a re-match: calls scanned and calls whose matches changed. */
  public record RematchStats(long callsScanned, long callsChanged) {}

  /** One call whose matches a re-match changes. */
  private record Change(long id, Map<Long, Integer> before, Map<Long, Integer> next) {}

  /** The result of one id range of a re-match. */
  private record Slice(int scanned, List<Change> changes) {}

  /** A stored tool call with its input still as text. */
  private record RawCall(long id, String toolUseId, String tool, String input, String status) {

    CallRow parse() {
      return new CallRow(id, toolUseId, tool, parseJson(input), ToolCall.Status.valueOf(status));
    }
  }

  /** A stored tool call as the classifier needs it. */
  record CallRow(long id, String toolUseId, String tool, JsonNode input, ToolCall.Status status) {

    /** The call as the pattern matcher sees it (no result body is stored). */
    ToolCall toCall() {
      return new ToolCall(
          toolUseId, tool, input, null, status, null, null, null, null, null, null, null, null,
          null, null);
    }
  }

  /**
   * Overwrites the pattern rows of the given definitions by name (MERGE), the built-in ones flagged
   * as built-in when they are unchanged from the built-in pack. Returns the id of each pattern by
   * name. Runs on the caller's connection. Used when the caller writes the definitions itself (the
   * re-match after a pattern is saved); seeding from a pattern source uses {@link #seedPatterns}.
   */
  static Map<String, Long> syncPatterns(Connection c, Collection<PatternDef> defs)
      throws SQLException {
    Map<String, PatternDef> builtin = builtinDefs();
    for (PatternDef d : defs) {
      mergePattern(c, d, builtin);
    }
    Map<String, Long> ids = new HashMap<>();
    for (PatternDef d : defs) {
      ids.put(d.name(), idOf(c, d.name()));
    }
    return ids;
  }

  /**
   * Seeds the definitions of a pattern source (the built-in pack or the pattern file) into the
   * {@code pattern} table, and returns the ids of those that are stored, by name. The pattern table
   * wins: a definition is inserted only when its name was never seeded before (see {@code
   * pattern_seeded}), so an edit made through the API is kept, and a pattern deleted through the
   * API is not recreated. Runs on the caller's connection.
   */
  static Map<String, Long> seedPatterns(Connection c, Collection<PatternDef> defs)
      throws SQLException {
    Map<String, PatternDef> builtin = builtinDefs();
    for (PatternDef d : defs) {
      if (isSeeded(c, d.name())) {
        continue;
      }
      if (findId(c, d.name()) == null) {
        mergePattern(c, d, builtin);
      }
      markSeeded(c, d.name());
    }
    Map<String, Long> ids = new HashMap<>();
    for (PatternDef d : defs) {
      Long id = findId(c, d.name());
      if (id != null) {
        ids.put(d.name(), id);
      }
    }
    return ids;
  }

  private static void mergePattern(Connection c, PatternDef d, Map<String, PatternDef> builtin)
      throws SQLException {
    Long groupId = d.group() == null ? null : groupId(c, d.group());
    try (PreparedStatement ps =
        c.prepareStatement(
            "MERGE INTO pattern (name, group_id, tool_glob, syntax, expression, field,"
                + " result_filter, priority, enabled, version, builtin)"
                + " KEY (name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
      IngestWriter.bind(ps, 1, d.name(), c);
      IngestWriter.bind(ps, 2, groupId, c);
      IngestWriter.bind(ps, 3, d.tool(), c);
      IngestWriter.bind(ps, 4, d.syntax().name(), c);
      IngestWriter.bind(ps, 5, d.expression(), c);
      IngestWriter.bind(ps, 6, d.field(), c);
      IngestWriter.bind(ps, 7, d.resultFilter().name(), c);
      IngestWriter.bind(ps, 8, d.priority(), c);
      IngestWriter.bind(ps, 9, d.enabled(), c);
      IngestWriter.bind(ps, 10, d.version(), c);
      IngestWriter.bind(ps, 11, d.equals(builtin.get(d.name())), c);
      ps.executeUpdate();
    }
  }

  private static boolean isSeeded(Connection c, String name) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pattern_seeded WHERE name = ?")) {
      ps.setString(1, name);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    }
  }

  private static void markSeeded(Connection c, String name) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("MERGE INTO pattern_seeded (name) KEY (name) VALUES (?)")) {
      ps.setString(1, name);
      ps.executeUpdate();
    }
  }

  /**
   * Seeds the built-in pattern pack into the {@code pattern} table (builtin=true). Idempotent: a
   * built-in is inserted once, so an edit or a deletion made through the API survives later runs.
   */
  public static void seedBuiltins(Database db) {
    List<PatternDef> defs = PatternLibrary.builtinFile().patterns();
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
              seedPatterns(c, defs);
              c.commit();
            } catch (SQLException | RuntimeException e) {
              c.rollback();
              throw e;
            } finally {
              c.setAutoCommit(autoCommit);
            }
          }
          return null;
        });
  }

  /**
   * Writes the {@code tool_call_match} rows of the calls of one session, in the ids of the rows
   * just inserted into {@code tool_call}. The ids are read back in insert order and checked against
   * the tool_use_id of each row. Returns the number of match rows written.
   */
  static int writeMatches(
      Connection c,
      String sessionId,
      List<Map<String, Object>> toolCallRows,
      PatternSet set,
      Map<String, Long> ids)
      throws SQLException {
    if (toolCallRows.isEmpty() || set.definitions().isEmpty()) {
      return 0;
    }
    List<CallRow> calls = new ArrayList<>(toolCallRows.size());
    List<String> expectedToolUseIds = new ArrayList<>(toolCallRows.size());
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT id, tool_use_id FROM tool_call WHERE session_id = ? ORDER BY id")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        for (Map<String, Object> row : toolCallRows) {
          if (!rs.next()) {
            throw new IllegalStateException("tool_call rows of " + sessionId + " are missing");
          }
          String toolUseId = (String) row.get("tool_use_id");
          String storedToolUseId = rs.getString(2);
          if (!java.util.Objects.equals(toolUseId, storedToolUseId)) {
            throw new IllegalStateException(
                "tool_call id order differs from insert order in session " + sessionId);
          }
          calls.add(
              new CallRow(
                  rs.getLong(1),
                  toolUseId,
                  (String) row.get("tool"),
                  (JsonNode) row.get("input"),
                  (ToolCall.Status) row.get("status")));
          expectedToolUseIds.add(toolUseId);
        }
      }
    }
    Map<String, Integer> versions = versionsOf(set);
    int written = 0;
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO tool_call_match (tool_call_id, pattern_id, pattern_version)"
                + " VALUES (?, ?, ?)")) {
      for (CallRow call : calls) {
        for (Map.Entry<Long, Integer> m : winners(set, ids, versions, call.toCall()).entrySet()) {
          ps.setLong(1, call.id());
          ps.setLong(2, m.getKey());
          ps.setInt(3, m.getValue());
          ps.addBatch();
          written++;
        }
      }
      ps.executeBatch();
    }
    return written;
  }

  /**
   * The pattern ids a call is classified under, with the pattern version of each: one in FIRST
   * mode, every matching one in ALL mode; empty when the call is unclassified.
   */
  static Map<Long, Integer> winners(
      PatternMatcher set, Map<String, Long> ids, Map<String, Integer> versions, ToolCall call) {
    Map<Long, Integer> out = new LinkedHashMap<>();
    for (PatternId p : set.match(call)) {
      if (PatternId.UNCLASSIFIED_NAME.equals(p.name())) {
        continue;
      }
      Long id = ids.get(p.name());
      if (id == null) {
        // Deleted through the API: the pattern table decides, so the call is not classified by it.
        continue;
      }
      out.put(id, versions.get(p.name()));
    }
    return out;
  }

  /**
   * Re-matches ONE pattern over the stored tool calls after it was created, edited or deleted, and
   * refreshes {@code pattern_stat_day} for the patterns whose matches changed.
   *
   * <p>{@code full} is the whole effective pattern set after the change. A call is re-evaluated
   * only when the changed pattern matches it now or already has a match row for it; its winners are
   * then recomputed with {@code full}, so first-match mode stays correct when the changed pattern
   * takes over a call or gives one back. A deleted pattern is absent from {@code full}; its match
   * rows are removed, but its {@code pattern} row is left for the caller to delete.
   *
   * @return the number of calls scanned and changed
   */
  public static RematchStats rematch(Database db, PatternSet full, String patternName) {
    return rematch(db, full, patternName, scanned -> {});
  }

  /**
   * As {@link #rematch(Database, PatternSet, String)}, reporting the number of calls scanned so far
   * after each batch, so that a background job can publish its progress.
   */
  public static RematchStats rematch(
      Database db, PatternSet full, String patternName, LongConsumer progress) {
    PatternDef def =
        full.definitions().stream()
            .filter(d -> d.name().equals(patternName))
            .findFirst()
            .orElse(null);
    PatternSet single =
        def == null ? PatternSet.EMPTY : PatternCompiler.compile(List.of(def), full.mode());
    Map<String, Long> ids = db.write(() -> syncInWriteTx(db, full));
    Map<String, Integer> versions = versionsOf(full);
    Long changedPatternId = db.write(() -> patternIdOrNull(db, patternName));

    long scanned = 0;
    long changed = 0;
    Set<Long> affected = new TreeSet<>();
    // Reading, parsing and matching run in parallel, one id range per task; each wave of ranges is
    // then written in one transaction, while the next wave is matched. Calls ingested after this
    // point are classified at ingest.
    Future<Void> pending = null;
    long[] bounds = idBounds(db);
    int wave = Runtime.getRuntime().availableProcessors();
    for (long from = bounds[0]; from <= bounds[1]; from += (long) wave * REMATCH_BATCH) {
      List<Slice> slices =
          LongStream.iterate(from, start -> start + REMATCH_BATCH)
              .limit(wave)
              .filter(start -> start <= bounds[1])
              .boxed()
              .toList()
              .parallelStream()
              .map(
                  start -> {
                    long end = start + REMATCH_BATCH - 1;
                    List<RawCall> calls = readCalls(db, start, end);
                    Map<Long, Map<Long, Integer>> current = readMatches(db, start, end);
                    List<Change> changes = new ArrayList<>();
                    for (RawCall raw : calls) {
                      CallRow r = raw.parse();
                      ToolCall call = r.toCall();
                      Map<Long, Integer> cur = current.getOrDefault(r.id(), Map.of());
                      boolean hasRow =
                          changedPatternId != null && cur.containsKey(changedPatternId);
                      boolean matchesNow =
                          def != null && !winners(single, ids, versions, call).isEmpty();
                      if (hasRow || matchesNow) {
                        Map<Long, Integer> next = winners(full, ids, versions, call);
                        if (!next.equals(cur)) {
                          changes.add(new Change(r.id(), cur, next));
                        }
                      }
                    }
                    return new Slice(calls.size(), changes);
                  })
              .toList();
      Map<Long, Map<Long, Integer>> toWrite = new LinkedHashMap<>();
      for (Slice slice : slices) {
        scanned += slice.scanned();
        for (Change change : slice.changes()) {
          changed++;
          toWrite.put(change.id(), change.next());
          affected.addAll(change.before().keySet());
          affected.addAll(change.next().keySet());
        }
      }
      if (!toWrite.isEmpty()) {
        await(pending);
        pending = db.submitWrite(() -> replaceMatches(db, toWrite));
      }
      progress.accept(scanned);
    }
    await(pending);
    if (changedPatternId != null) {
      affected.add(changedPatternId);
    }
    if (!affected.isEmpty()) {
      db.write(() -> refreshStatsForPatterns(db, affected));
    }

    return new RematchStats(scanned, changed);
  }

  /**
   * The projects and days of the tool calls of a session. Ingest reads this before the session's
   * rows are replaced and after, then calls {@link #refreshStatsForDays} for both sets.
   */
  static Map<Long, Set<LocalDate>> statDaysOf(Connection c, String sessionId) throws SQLException {
    Map<Long, Set<LocalDate>> out = new LinkedHashMap<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT DISTINCT s.project_id, CAST(t.ts AS DATE) FROM tool_call t"
                + " JOIN session s ON s.session_id = t.session_id"
                + " WHERE t.session_id = ? AND t.ts IS NOT NULL AND s.project_id IS NOT NULL")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.computeIfAbsent(rs.getLong(1), k -> new TreeSet<>())
              .add(rs.getObject(2, LocalDate.class));
        }
      }
    }
    return out;
  }

  /** Merges the day sets of two maps into the first one. */
  static void mergeDays(Map<Long, Set<LocalDate>> into, Map<Long, Set<LocalDate>> more) {
    more.forEach(
        (project, days) -> into.computeIfAbsent(project, k -> new TreeSet<>()).addAll(days));
  }

  /**
   * Recomputes {@code pattern_stat_day} for the given projects and days from the stored calls and
   * matches. Runs on the caller's connection, inside its transaction.
   */
  static void refreshStatsForDays(Connection c, Map<Long, Set<LocalDate>> days)
      throws SQLException {
    for (Map.Entry<Long, Set<LocalDate>> e : days.entrySet()) {
      if (e.getValue().isEmpty()) {
        continue;
      }
      String in = String.join(", ", Collections.nCopies(e.getValue().size(), "?"));
      try (PreparedStatement ps =
          c.prepareStatement(
              "DELETE FROM pattern_stat_day WHERE project_id = ? AND \"day\" IN (" + in + ")")) {
        ps.setLong(1, e.getKey());
        int i = 2;
        for (LocalDate d : e.getValue()) {
          ps.setObject(i++, d);
        }
        ps.executeUpdate();
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              STATS_SELECT
                  + " WHERE s.project_id = ? AND t.ts IS NOT NULL AND CAST(t.ts AS DATE) IN ("
                  + in
                  + ") GROUP BY m.pattern_id, s.project_id, CAST(t.ts AS DATE)")) {
        ps.setLong(1, e.getKey());
        int i = 2;
        for (LocalDate d : e.getValue()) {
          ps.setObject(i++, d);
        }
        ps.executeUpdate();
      }
    }
  }

  private static final String STATS_SELECT =
      "INSERT INTO pattern_stat_day (pattern_id, project_id, \"day\", calls, errors, p50, p95,"
          + " bytes) SELECT m.pattern_id, s.project_id, CAST(t.ts AS DATE), COUNT(*),"
          + " SUM(CASE WHEN t.is_error THEN 1 ELSE 0 END),"
          + " PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY t.latency_ms),"
          + " PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY t.latency_ms),"
          + " SUM(t.result_bytes)"
          + " FROM tool_call t JOIN tool_call_match m ON m.tool_call_id = t.id"
          + " JOIN session s ON s.session_id = t.session_id";

  /** The statistics key of one {@code pattern_stat_day} row. */
  private record StatKey(long patternId, long projectId, LocalDate day) {}

  /** The calls of one {@code pattern_stat_day} row, accumulated in memory. */
  private static final class DayStat {
    private long calls;
    private long errors;
    private long bytes;
    private long[] latencies = new long[16];
    private int size;

    void add(boolean error, long resultBytes) {
      calls++;
      errors += error ? 1 : 0;
      bytes += resultBytes;
    }

    void addLatency(long latency) {
      if (size == latencies.length) {
        latencies = Arrays.copyOf(latencies, size * 2);
      }
      latencies[size++] = latency;
    }

    void merge(DayStat other) {
      calls += other.calls;
      errors += other.errors;
      bytes += other.bytes;
      for (int i = 0; i < other.size; i++) {
        addLatency(other.latencies[i]);
      }
    }

    /** As SQL {@code PERCENTILE_CONT}, in exact arithmetic; the latencies must be sorted. */
    Double percentile(String fraction) {
      if (size == 0) {
        return null;
      }
      BigDecimal rank = new BigDecimal(fraction).multiply(BigDecimal.valueOf(size - 1L));
      int low = rank.intValue();
      BigDecimal value = BigDecimal.valueOf(latencies[low]);
      BigDecimal weight = rank.subtract(BigDecimal.valueOf(low));
      if (weight.signum() != 0) {
        value = value.add(weight.multiply(BigDecimal.valueOf(latencies[low + 1] - latencies[low])));
      }
      return value.doubleValue();
    }
  }

  /**
   * Recomputes the day statistics of the given patterns over all projects. The values are those of
   * {@link #STATS_SELECT}, but aggregated here from id ranges read in parallel: one SQL aggregate
   * over hundreds of thousands of calls is single-threaded and too slow for a re-match. Must run on
   * the writer thread, so that no ingest changes the calls between the read and the write.
   */
  private static Void refreshStatsForPatterns(Database db, Set<Long> patternIds)
      throws SQLException {
    long[] bounds = idBounds(db);
    Map<String, Long> projects = sessionProjects(db);
    Map<StatKey, DayStat> stats = new HashMap<>();
    LongStream.iterate(bounds[0], start -> start <= bounds[1], start -> start + REMATCH_BATCH)
        .boxed()
        .toList()
        .parallelStream()
        .map(start -> readStats(db, patternIds, projects, start, start + REMATCH_BATCH - 1))
        .toList()
        .forEach(
            part -> part.forEach((k, v) -> stats.computeIfAbsent(k, x -> new DayStat()).merge(v)));
    try (Connection c = db.dataSource().getConnection()) {
      boolean autoCommit = c.getAutoCommit();
      c.setAutoCommit(false);
      try (PreparedStatement del =
              c.prepareStatement("DELETE FROM pattern_stat_day WHERE pattern_id = ?");
          PreparedStatement ins =
              c.prepareStatement(
                  "INSERT INTO pattern_stat_day (pattern_id, project_id, \"day\", calls, errors,"
                      + " p50, p95, bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
        for (Long id : patternIds) {
          del.setLong(1, id);
          del.executeUpdate();
        }
        for (Map.Entry<StatKey, DayStat> e : stats.entrySet()) {
          DayStat stat = e.getValue();
          Arrays.sort(stat.latencies, 0, stat.size);
          ins.setLong(1, e.getKey().patternId());
          ins.setLong(2, e.getKey().projectId());
          ins.setObject(3, e.getKey().day());
          ins.setLong(4, stat.calls);
          ins.setLong(5, stat.errors);
          ins.setObject(6, stat.percentile("0.5"));
          ins.setObject(7, stat.percentile("0.95"));
          ins.setLong(8, stat.bytes);
          ins.addBatch();
        }
        ins.executeBatch();
        c.commit();
      } catch (SQLException | RuntimeException e) {
        c.rollback();
        throw e;
      } finally {
        c.setAutoCommit(autoCommit);
      }
    }
    return null;
  }

  private static Map<String, Long> sessionProjects(Database db) throws SQLException {
    Map<String, Long> out = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT session_id, project_id FROM session WHERE project_id IS NOT NULL");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        out.put(rs.getString(1), rs.getLong(2));
      }
    }
    return out;
  }

  /**
   * The statistics of the given patterns over one id range. Matches and calls are read with two
   * plain range queries: a SQL join lets the planner pick an order that rescans every call.
   */
  private static Map<StatKey, DayStat> readStats(
      Database db, Set<Long> patternIds, Map<String, Long> projects, long fromId, long toId) {
    Map<Long, Map<Long, Integer>> matches = readMatches(db, fromId, toId);
    Map<StatKey, DayStat> out = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT id, session_id, CAST(ts AS DATE), is_error, latency_ms, result_bytes"
                    + " FROM tool_call WHERE id BETWEEN ? AND ? AND ts IS NOT NULL")) {
      ps.setLong(1, fromId);
      ps.setLong(2, toId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          Long project = projects.get(rs.getString(2));
          if (project == null) {
            continue;
          }
          for (Long patternId : matches.getOrDefault(rs.getLong(1), Map.of()).keySet()) {
            if (!patternIds.contains(patternId)) {
              continue;
            }
            DayStat stat =
                out.computeIfAbsent(
                    new StatKey(patternId, project, rs.getObject(3, LocalDate.class)),
                    k -> new DayStat());
            stat.add(rs.getBoolean(4), rs.getLong(6));
            long latency = rs.getLong(5);
            if (!rs.wasNull()) {
              stat.addLatency(latency);
            }
          }
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read tool call statistics", e);
    }
    return out;
  }

  private static void await(Future<Void> write) {
    if (write == null) {
      return;
    }
    try {
      write.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while waiting for a database write", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("database write failed", e.getCause());
    }
  }

  /** Replaces the match rows of each call in one transaction on the writer thread. */
  private static Void replaceMatches(Database db, Map<Long, Map<Long, Integer>> rows)
      throws SQLException {
    try (Connection c = db.dataSource().getConnection()) {
      boolean autoCommit = c.getAutoCommit();
      c.setAutoCommit(false);
      try {
        // The calls were read outside this transaction: an ingest may have replaced some since.
        try (PreparedStatement del =
                c.prepareStatement("DELETE FROM tool_call_match WHERE tool_call_id = ?");
            PreparedStatement ins =
                c.prepareStatement(
                    "INSERT INTO tool_call_match (tool_call_id, pattern_id, pattern_version)"
                        + " SELECT id, CAST(? AS BIGINT), CAST(? AS INTEGER) FROM tool_call"
                        + " WHERE id = ?")) {
          for (Map.Entry<Long, Map<Long, Integer>> e : rows.entrySet()) {
            del.setLong(1, e.getKey());
            del.addBatch();
            for (Map.Entry<Long, Integer> m : e.getValue().entrySet()) {
              ins.setLong(1, m.getKey());
              ins.setInt(2, m.getValue());
              ins.setLong(3, e.getKey());
              ins.addBatch();
            }
          }
          del.executeBatch();
          ins.executeBatch();
        }
        c.commit();
      } catch (SQLException | RuntimeException e) {
        c.rollback();
        throw e;
      } finally {
        c.setAutoCommit(autoCommit);
      }
    }
    return null;
  }

  private static Map<String, Long> syncInWriteTx(Database db, PatternSet full) throws SQLException {
    try (Connection c = db.dataSource().getConnection()) {
      boolean autoCommit = c.getAutoCommit();
      c.setAutoCommit(false);
      try {
        Map<String, Long> ids = syncPatterns(c, full.definitions());
        c.commit();
        return ids;
      } catch (SQLException | RuntimeException e) {
        c.rollback();
        throw e;
      } finally {
        c.setAutoCommit(autoCommit);
      }
    }
  }

  private static Long patternIdOrNull(Database db, String name) throws SQLException {
    try (Connection c = db.dataSource().getConnection()) {
      return findId(c, name);
    }
  }

  /** The smallest and largest tool call id; an empty range when there is none. */
  private static long[] idBounds(Database db) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement("SELECT MIN(id), MAX(id) FROM tool_call");
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      long min = rs.getLong(1);
      return rs.wasNull() ? new long[] {1, 0} : new long[] {min, rs.getLong(2)};
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read tool calls", e);
    }
  }

  private static List<RawCall> readCalls(Database db, long fromId, long toId) {
    List<RawCall> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT id, tool_use_id, tool, input, status FROM tool_call"
                    + " WHERE id BETWEEN ? AND ? ORDER BY id")) {
      ps.setLong(1, fromId);
      ps.setLong(2, toId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(
              new RawCall(
                  rs.getLong(1),
                  rs.getString(2),
                  rs.getString(3),
                  rs.getString(4),
                  rs.getString(5)));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read tool calls", e);
    }
    return out;
  }

  private static Map<Long, Map<Long, Integer>> readMatches(Database db, long fromId, long toId) {
    Map<Long, Map<Long, Integer>> out = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT tool_call_id, pattern_id, pattern_version FROM tool_call_match"
                    + " WHERE tool_call_id BETWEEN ? AND ?")) {
      ps.setLong(1, fromId);
      ps.setLong(2, toId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
              .put(rs.getLong(2), rs.getInt(3));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read tool call matches", e);
    }
    return out;
  }

  private static JsonNode parseJson(String text) {
    if (text == null) {
      return null;
    }
    try {
      return JSON.readTree(text);
    } catch (IOException e) {
      throw new IllegalStateException("stored tool input is not JSON", e);
    }
  }

  private static Map<String, Integer> versionsOf(PatternSet set) {
    Map<String, Integer> out = new HashMap<>();
    for (PatternDef d : set.definitions()) {
      out.put(d.name(), d.version());
    }
    return out;
  }

  private static Map<String, PatternDef> builtinDefs() {
    Map<String, PatternDef> out = new HashMap<>();
    for (PatternDef d : PatternLibrary.builtinFile().patterns()) {
      out.put(d.name(), d);
    }
    return out;
  }

  private static Long groupId(Connection c, String name) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("MERGE INTO pattern_group (name) KEY (name) VALUES (?)")) {
      ps.setString(1, name);
      ps.executeUpdate();
    }
    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pattern_group WHERE name = ?")) {
      ps.setString(1, name);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  private static long idOf(Connection c, String name) throws SQLException {
    Long id = findId(c, name);
    if (id == null) {
      throw new IllegalStateException("pattern " + name + " was not stored");
    }
    return id;
  }

  private static Long findId(Connection c, String name) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pattern WHERE name = ?")) {
      ps.setString(1, name);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getLong(1) : null;
      }
    }
  }
}
