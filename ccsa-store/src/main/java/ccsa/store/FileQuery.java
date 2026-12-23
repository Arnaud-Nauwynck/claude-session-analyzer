package ccsa.store;

import ccsa.core.schema.ColumnKind;
import ccsa.store.grid.GridColumn;
import ccsa.store.grid.GridQueryTranslator;
import ccsa.store.grid.GridRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.Table;
import org.jooq.impl.DSL;

/**
 * The read queries of the Files screens (E18): counters per directory or file, the calls that
 * targeted a path, and their series and sessions.
 *
 * <p>Counters come from the {@code dir_stat} rollup when the filter is empty, and else from {@code
 * file_event} joined to {@code path_closure}. Both give the same values for the same events. Only
 * paths with at least one counted event are returned.
 */
public final class FileQuery {

  /** Deepest level {@link #tree} returns below the requested directory. */
  public static final int MAX_TREE_DEPTH = 10;

  private FileQuery() {}

  /** The kinds of file access, as stored. */
  public enum Kind {
    SCANNED,
    READ,
    WRITTEN,
    DELETED
  }

  /** Whether a query covers a path alone or everything below it too. */
  public enum Scope {
    NODE,
    SUBTREE
  }

  /** Which paths {@link #files} lists. */
  public enum PathType {
    FILE,
    DIR
  }

  /**
   * The standard filters. Null means no restriction.
   *
   * @param from the first instant, inclusive
   * @param to the last instant, exclusive
   * @param branch a git branch the session was on
   * @param pattern the name of a tool pattern (E17) the call is classified under
   * @param toolOnly whether events found by the Bash heuristic are left out
   * @param includeSubagents whether events of subagents are counted
   */
  public record FileFilter(
      OffsetDateTime from,
      OffsetDateTime to,
      String sessionId,
      String branch,
      String pattern,
      boolean toolOnly,
      boolean includeSubagents) {

    /** Every event. */
    public static final FileFilter NONE = new FileFilter(null, null, null, null, null, false, true);

    boolean isEmpty() {
      return equals(NONE);
    }
  }

  /** One path row with its project. */
  public record Node(
      long id, long projectId, String project, String path, String name, boolean isDir) {}

  /** One ancestor of a path, for a breadcrumb. */
  public record Crumb(long id, String name) {}

  /** A page of rows and the number of rows of the whole result. */
  public record Page(List<Map<String, Object>> rows, long lastRow) {}

  /** SQL text with its bind values. */
  private record Sql(String text, List<Object> args) {}

  /** The counters every query returns, in output order. */
  private static final Map<String, ColumnKind> COUNTERS = counters();

  private static final String NODE_COLUMNS =
      "p.id AS \"id\", p.parent_id AS \"parentId\", pr.encoded_dir AS \"project\","
          + " p.name AS \"name\", p.rel_path AS \"path\", p.depth AS \"depth\","
          + " (p.is_dir OR EXISTS (SELECT 1 FROM path ch WHERE ch.parent_id = p.id)) AS \"isDir\"";

  // ------------------------------------------------------------------ lookups

  /** The id of a project by its encoded directory name. */
  public static Optional<Long> projectId(Database db, String encodedDir) {
    return read(
        db,
        new Sql("SELECT id FROM project WHERE encoded_dir = ?", List.of(encodedDir)),
        rs -> rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty());
  }

  /** A path row by id. */
  public static Optional<Node> node(Database db, long pathId) {
    return read(
        db,
        new Sql(
            "SELECT p.id, p.project_id, pr.encoded_dir, p.rel_path, p.name,"
                + " p.is_dir OR EXISTS (SELECT 1 FROM path ch WHERE ch.parent_id = p.id)"
                + " FROM path p JOIN project pr ON pr.id = p.project_id WHERE p.id = ?",
            List.of(pathId)),
        rs ->
            rs.next()
                ? Optional.of(
                    new Node(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getBoolean(6)))
                : Optional.empty());
  }

  /** The ancestors of a path from its root down, the path itself last. */
  public static List<Crumb> breadcrumb(Database db, long pathId) {
    return read(
        db,
        new Sql(
            "SELECT p.id, p.name FROM path_closure pc JOIN path p ON p.id = pc.ancestor_id"
                + " WHERE pc.descendant_id = ? ORDER BY pc.distance DESC",
            List.of(pathId)),
        rs -> {
          List<Crumb> out = new ArrayList<>();
          while (rs.next()) {
            out.add(new Crumb(rs.getLong(1), rs.getString(2)));
          }
          return out;
        });
  }

  // ------------------------------------------------------------------ counters per path

  /**
   * The paths below a directory with their counters: parents before children, directories before
   * files, then by name.
   *
   * @param projectId the project whose roots are listed; null means every project. Ignored when
   *     {@code parentId} is set
   * @param parentId the directory, or null for the roots (the repo root and the synthetic ones)
   * @param depth how many levels to return, 1 for the direct children
   */
  public static List<Map<String, Object>> tree(
      Database db, Long projectId, Long parentId, int depth, FileFilter filter) {
    if (depth < 1 || depth > MAX_TREE_DEPTH) {
      throw new IllegalArgumentException("depth must be 1 to " + MAX_TREE_DEPTH);
    }
    Sql scope;
    if (parentId != null) {
      scope =
          new Sql(
              "SELECT up.descendant_id FROM path_closure up WHERE up.ancestor_id = ?"
                  + " AND up.distance BETWEEN 1 AND ?",
              List.of(parentId, depth));
    } else {
      List<Object> args = new ArrayList<>(List.of(depth - 1));
      if (projectId != null) {
        args.add(projectId);
      }
      scope =
          new Sql(
              "SELECT up.descendant_id FROM path_closure up JOIN path r ON r.id = up.ancestor_id"
                  + " WHERE r.parent_id IS NULL AND up.distance <= ?"
                  + (projectId == null ? "" : " AND r.project_id = ?"),
              args);
    }
    Sql nodes = nodesWithCounters(scope, filter);
    return rows(
        db,
        new Sql(
            "SELECT * FROM ("
                + nodes.text()
                + ") n ORDER BY n.\"depth\", n.\"isDir\" DESC, n.\"name\", n.\"id\"",
            nodes.args()));
  }

  /**
   * A flat grid of files or directories with their counters, sortable and filterable by any column.
   *
   * @param projectId the project, or null for every project
   * @param under only paths below this directory, or null
   */
  public static Page files(
      Database db,
      Long projectId,
      Long under,
      PathType type,
      FileFilter filter,
      GridRequest request) {
    String isDir = "(q.is_dir OR EXISTS (SELECT 1 FROM path ch WHERE ch.parent_id = q.id))";
    StringBuilder sql =
        new StringBuilder("SELECT q.id FROM path q WHERE ")
            .append(type == PathType.DIR ? isDir : "NOT " + isDir);
    List<Object> args = new ArrayList<>();
    if (projectId != null) {
      sql.append(" AND q.project_id = ?");
      args.add(projectId);
    }
    if (under != null) {
      sql.append(
          " AND q.id IN (SELECT up.descendant_id FROM path_closure up WHERE up.ancestor_id = ?"
              + " AND up.distance > 0)");
      args.add(under);
    }
    Map<String, ColumnKind> columns = new LinkedHashMap<>();
    columns.put("id", ColumnKind.LONG);
    columns.put("parentId", ColumnKind.LONG);
    columns.put("project", ColumnKind.STRING);
    columns.put("name", ColumnKind.STRING);
    columns.put("path", ColumnKind.STRING);
    columns.put("depth", ColumnKind.LONG);
    columns.put("isDir", ColumnKind.BOOL);
    columns.putAll(COUNTERS);
    return page(
        db, nodesWithCounters(new Sql(sql.toString(), args), filter), columns, "id", request);
  }

  /**
   * The counters of one path, all zero when nothing matches, plus {@code readBeforeWriteFiles}
   * (written files that the same session had read before) and {@code scannedOnlyFiles} (scanned
   * files that were never read), and their ratios to the written and the scanned files. A ratio is
   * null when there is no such file.
   */
  public static Map<String, Object> summary(
      Database db, Node node, Scope scope, FileFilter filter) {
    Sql events = eventsOf(node, scope, filter);
    Map<String, Object> out =
        rows(db, new Sql("SELECT " + eventCounters() + events.text(), events.args())).get(0);
    Map<String, Object> derived =
        rows(
                db,
                new Sql(
                    "SELECT COUNT(CASE WHEN f.rbw = 1 THEN 1 END) AS \"readBeforeWriteFiles\","
                        + " COUNT(CASE WHEN f.s > 0 AND f.r = 0 THEN 1 END) AS \"scannedOnlyFiles\""
                        + " FROM (SELECT x.path_id, SUM(x.s) AS s, SUM(x.r) AS r,"
                        + " MAX(CASE WHEN x.first_read < x.last_write THEN 1 ELSE 0 END) AS rbw"
                        + " FROM (SELECT fe.path_id, fe.session_id,"
                        + " COUNT(CASE WHEN fe.kind = 'SCANNED' THEN 1 END) AS s,"
                        + " COUNT(CASE WHEN fe.kind = 'READ' THEN 1 END) AS r,"
                        + " MIN(CASE WHEN fe.kind = 'READ' THEN fe.ts END) AS first_read,"
                        + " MAX(CASE WHEN fe.kind = 'WRITTEN' THEN fe.ts END) AS last_write"
                        + events.text()
                        + " GROUP BY fe.path_id, fe.session_id) x GROUP BY x.path_id) f",
                    events.args()))
            .get(0);
    out.putAll(derived);
    out.put("readBeforeWriteRatio", ratio(out, "readBeforeWriteFiles", "writtenFiles"));
    out.put("scannedOnlyRatio", ratio(out, "scannedOnlyFiles", "scannedFiles"));
    return out;
  }

  private static Double ratio(Map<String, Object> row, String part, String whole) {
    long n = ((Number) row.get(whole)).longValue();
    return n == 0 ? null : ((Number) row.get(part)).doubleValue() / n;
  }

  // ------------------------------------------------------------------ calls of one path

  /**
   * A grid of the tool calls that targeted a path, one row per call. A call that hit several files
   * is one row with their number in {@code filesHit}; {@code targetPath} is then the first of them,
   * relative to the path.
   *
   * @param kind only events of this kind, or null for all
   */
  public static Page messages(
      Database db, Node node, Scope scope, Kind kind, FileFilter filter, GridRequest request) {
    Sql events = eventsOf(node, scope, filter);
    // The prefix of the paths below the node, cut off to make them relative to it.
    int start = node.path().equals(PathStore.REPO_ROOT) ? 1 : node.path().length() + 2;
    List<Object> args = new ArrayList<>(List.of(node.id(), start));
    args.addAll(events.args());
    if (kind != null) {
      args.add(kind.name());
    }
    String calls =
        "SELECT fe.session_id, fe.tool_use_id, MIN(fe.agent_id) AS agent_id,"
            + " MIN(fe.entry_uuid) AS entry_uuid, MIN(fe.tool) AS tool, MIN(fe.ts) AS ts,"
            + " MIN(CASE WHEN p.id = ? THEN p.name ELSE SUBSTRING(p.rel_path, ?) END) AS target,"
            + " COUNT(DISTINCT fe.path_id) AS files,"
            + " LISTAGG(DISTINCT fe.kind, ',') WITHIN GROUP (ORDER BY fe.kind) AS kinds,"
            + " MAX(CASE WHEN fe.source = 'TOOL' THEN 0 ELSE 1 END) = 1 AS heuristic,"
            + sum("fe.lines", "lines")
            + ", "
            + sum("fe.lines_added", "added")
            + ", "
            + sum("fe.lines_removed", "removed")
            + events.text()
            + (kind == null ? "" : " AND fe.kind = ?")
            + " AND fe.tool_use_id IS NOT NULL GROUP BY fe.session_id, fe.tool_use_id";
    Sql rows =
        new Sql(
            "SELECT m.ts AS \"ts\", m.session_id AS \"sessionId\", s.title AS \"sessionTitle\","
                + " m.agent_id AS \"agentId\", m.tool AS \"tool\", m.target AS \"targetPath\","
                + " m.files AS \"filesHit\", m.kinds AS \"kinds\", m.heuristic AS \"heuristic\","
                + " t.input_digest AS \"inputSummary\", t.status AS \"status\","
                + " m.\"lines\" AS \"lines\", m.\"added\" AS \"linesAdded\","
                + " m.\"removed\" AS \"linesRemoved\", m.tool_use_id AS \"toolUseId\","
                + " m.entry_uuid AS \"entryUuid\", m.session_id || ' ' || m.tool_use_id AS \"key\""
                + " FROM ("
                + calls
                + ") m JOIN session s ON s.session_id = m.session_id"
                + " LEFT JOIN tool_call t ON t.tool_use_id = m.tool_use_id"
                + " AND t.session_id = m.session_id",
            args);
    Map<String, ColumnKind> columns = new LinkedHashMap<>();
    columns.put("ts", ColumnKind.INSTANT);
    columns.put("sessionId", ColumnKind.STRING);
    columns.put("sessionTitle", ColumnKind.STRING);
    columns.put("agentId", ColumnKind.STRING);
    columns.put("tool", ColumnKind.STRING);
    columns.put("targetPath", ColumnKind.STRING);
    columns.put("filesHit", ColumnKind.LONG);
    columns.put("kinds", ColumnKind.STRING);
    columns.put("heuristic", ColumnKind.BOOL);
    columns.put("inputSummary", ColumnKind.STRING);
    columns.put("status", ColumnKind.STRING);
    columns.put("lines", ColumnKind.LONG);
    columns.put("linesAdded", ColumnKind.LONG);
    columns.put("linesRemoved", ColumnKind.LONG);
    columns.put("toolUseId", ColumnKind.STRING);
    columns.put("entryUuid", ColumnKind.STRING);
    return page(db, rows, columns, "key", request);
  }

  /**
   * Events per kind for each UTC day, or each ISO week (dated by its Monday), oldest first. Buckets
   * without events are left out.
   */
  public static List<Map<String, Object>> series(
      Database db, Node node, Scope scope, boolean weekly, FileFilter filter) {
    Sql events = eventsOf(node, scope, filter);
    // Days since the epoch, so that the day does not depend on the time zone of the server.
    String day = "CAST(FLOOR(EXTRACT(EPOCH FROM fe.ts) / 86400) AS BIGINT)";
    Map<LocalDate, long[]> buckets =
        read(
            db,
            new Sql(
                "SELECT "
                    + day
                    + ", fe.kind, COUNT(*)"
                    + events.text()
                    + " AND fe.ts IS NOT NULL GROUP BY "
                    + day
                    + ", fe.kind",
                events.args()),
            rs -> {
              Map<LocalDate, long[]> out = new TreeMap<>();
              while (rs.next()) {
                LocalDate d = LocalDate.ofEpochDay(rs.getLong(1));
                if (weekly) {
                  d = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                }
                out.computeIfAbsent(d, k -> new long[Kind.values().length])[
                        Kind.valueOf(rs.getString(2)).ordinal()] +=
                    rs.getLong(3);
              }
              return out;
            });
    List<Map<String, Object>> out = new ArrayList<>();
    buckets.forEach(
        (d, counts) -> {
          Map<String, Object> row = new LinkedHashMap<>();
          row.put("bucket", d.toString());
          for (Kind k : Kind.values()) {
            row.put(k.name().toLowerCase(java.util.Locale.ROOT), counts[k.ordinal()]);
          }
          out.add(row);
        });
    return out;
  }

  /** The sessions that touched a path with their counters, the most recent access first. */
  public static List<Map<String, Object>> sessions(
      Database db, Node node, Scope scope, FileFilter filter) {
    Sql events = eventsOf(node, scope, filter);
    return rows(
        db,
        new Sql(
            "SELECT a.session_id AS \"sessionId\", s.title AS \"title\","
                + " s.git_branch AS \"gitBranch\", s.start AS \"start\", "
                + String.join(
                    ", ",
                    COUNTERS.keySet().stream()
                        .filter(n -> !n.equals("sessions"))
                        .map(n -> "a.\"" + n + "\"")
                        .toList())
                + " FROM (SELECT fe.session_id, "
                + eventCounters()
                + events.text()
                + " GROUP BY fe.session_id) a JOIN session s ON s.session_id = a.session_id"
                + " ORDER BY a.\"lastAccess\" DESC NULLS LAST, a.session_id",
            events.args()));
  }

  // ------------------------------------------------------------------ SQL parts

  /** {@code FROM ... WHERE ...} of the file events of one path, as {@code fe} and {@code p}. */
  private static Sql eventsOf(Node node, Scope scope, FileFilter filter) {
    Sql f = conditions(filter);
    List<Object> args = new ArrayList<>();
    args.add(node.id());
    args.addAll(f.args());
    String from =
        scope == Scope.NODE
            ? " FROM file_event fe JOIN path p ON p.id = fe.path_id WHERE fe.path_id = ?"
            : " FROM path_closure pc JOIN file_event fe ON fe.path_id = pc.descendant_id"
                + " JOIN path p ON p.id = fe.path_id WHERE pc.ancestor_id = ?";
    return new Sql(from + f.text(), args);
  }

  /** The conditions of a filter on {@code fe}, each starting with {@code AND}. */
  private static Sql conditions(FileFilter f) {
    StringBuilder sql = new StringBuilder();
    List<Object> args = new ArrayList<>();
    if (f.from() != null) {
      sql.append(" AND fe.ts >= ?");
      args.add(f.from());
    }
    if (f.to() != null) {
      sql.append(" AND fe.ts < ?");
      args.add(f.to());
    }
    if (f.sessionId() != null) {
      sql.append(" AND fe.session_id = ?");
      args.add(f.sessionId());
    }
    if (f.branch() != null) {
      sql.append(
          " AND fe.session_id IN (SELECT b.session_id FROM session b WHERE b.git_branch = ?"
              + " OR ARRAY_CONTAINS(b.git_branches, CAST(? AS VARCHAR)))");
      args.add(f.branch());
      args.add(f.branch());
    }
    if (f.pattern() != null) {
      sql.append(
          " AND (fe.session_id, fe.tool_use_id) IN (SELECT t.session_id, t.tool_use_id"
              + " FROM pattern pt JOIN tool_call_match m ON m.pattern_id = pt.id"
              + " JOIN tool_call t ON t.id = m.tool_call_id WHERE pt.name = ?)");
      args.add(f.pattern());
    }
    if (f.toolOnly()) {
      sql.append(" AND fe.source <> 'BASH_HEURISTIC'");
    }
    if (!f.includeSubagents()) {
      sql.append(" AND fe.agent_id IS NULL");
    }
    return new Sql(sql.toString(), args);
  }

  /** The path columns and counters of the paths that {@code scope} selects by id. */
  private static Sql nodesWithCounters(Sql scope, FileFilter filter) {
    List<Object> args = new ArrayList<>(scope.args());
    String counters;
    if (filter.isEmpty()) {
      counters =
          "SELECT ds.path_id, "
              + rollupCounters()
              + " FROM dir_stat ds JOIN dir_total dt ON dt.path_id = ds.path_id"
              + " WHERE ds.path_id IN ("
              + scope.text()
              + ") GROUP BY ds.path_id";
    } else {
      Sql f = conditions(filter);
      args.addAll(f.args());
      counters =
          "SELECT pc.ancestor_id AS path_id, "
              + eventCounters()
              + " FROM path_closure pc JOIN file_event fe ON fe.path_id = pc.descendant_id"
              + " WHERE pc.ancestor_id IN ("
              + scope.text()
              + ")"
              + f.text()
              + " GROUP BY pc.ancestor_id";
    }
    return new Sql(
        "SELECT "
            + NODE_COLUMNS
            + ", "
            + String.join(", ", COUNTERS.keySet().stream().map(n -> "a.\"" + n + "\"").toList())
            + " FROM ("
            + counters
            + ") a JOIN path p ON p.id = a.path_id JOIN project pr ON pr.id = p.project_id",
        args);
  }

  /** {@link #COUNTERS} aggregated from {@code file_event} rows {@code fe}. */
  private static String eventCounters() {
    List<String> out = new ArrayList<>();
    for (Kind k : Kind.values()) {
      out.add(
          "COUNT(CASE WHEN fe.kind = '" + k + "' THEN 1 END) AS \"" + counterName(k, "") + "\"");
    }
    out.add("COUNT(*) AS \"events\"");
    for (Kind k : Kind.values()) {
      out.add(
          "COUNT(DISTINCT CASE WHEN fe.kind = '"
              + k
              + "' THEN fe.path_id END) AS \""
              + counterName(k, "Files")
              + "\"");
    }
    out.add("COUNT(DISTINCT fe.path_id) AS \"files\"");
    out.add(sum("CASE WHEN fe.kind = 'READ' THEN fe.lines END", "linesRead"));
    out.add(sum("fe.lines_added", "linesAdded"));
    out.add(sum("fe.lines_removed", "linesRemoved"));
    out.add("COUNT(DISTINCT fe.session_id) AS \"sessions\"");
    out.add("MIN(fe.ts) AS \"firstAccess\"");
    out.add("MAX(fe.ts) AS \"lastAccess\"");
    return String.join(", ", out);
  }

  /** {@link #COUNTERS} from the {@code dir_stat} rows {@code ds}, one per kind, of a path. */
  private static String rollupCounters() {
    List<String> out = new ArrayList<>();
    for (Kind k : Kind.values()) {
      out.add(sum("CASE WHEN ds.kind = '" + k + "' THEN ds.events END", counterName(k, "")));
    }
    out.add(sum("ds.events", "events"));
    for (Kind k : Kind.values()) {
      out.add(
          sum(
              "CASE WHEN ds.kind = '" + k + "' THEN ds.distinct_files END",
              counterName(k, "Files")));
    }
    out.add("MAX(dt.files) AS \"files\"");
    out.add(sum("CASE WHEN ds.kind = 'READ' THEN ds.lines END", "linesRead"));
    out.add(sum("ds.lines_added", "linesAdded"));
    out.add(sum("ds.lines_removed", "linesRemoved"));
    out.add("MAX(dt.sessions) AS \"sessions\"");
    out.add("MIN(ds.first_ts) AS \"firstAccess\"");
    out.add("MAX(ds.last_ts) AS \"lastAccess\"");
    return String.join(", ", out);
  }

  /** A sum that is 0 without rows and stays a BIGINT (H2 widens a sum of them to NUMERIC). */
  private static String sum(String expression, String name) {
    return "CAST(COALESCE(SUM(" + expression + "), 0) AS BIGINT) AS \"" + name + "\"";
  }

  private static String counterName(Kind kind, String suffix) {
    return kind.name().toLowerCase(java.util.Locale.ROOT) + suffix;
  }

  private static Map<String, ColumnKind> counters() {
    Map<String, ColumnKind> m = new LinkedHashMap<>();
    for (Kind k : Kind.values()) {
      m.put(counterName(k, ""), ColumnKind.LONG);
    }
    m.put("events", ColumnKind.LONG);
    for (Kind k : Kind.values()) {
      m.put(counterName(k, "Files"), ColumnKind.LONG);
    }
    m.put("files", ColumnKind.LONG);
    m.put("linesRead", ColumnKind.LONG);
    m.put("linesAdded", ColumnKind.LONG);
    m.put("linesRemoved", ColumnKind.LONG);
    m.put("sessions", ColumnKind.LONG);
    m.put("firstAccess", ColumnKind.INSTANT);
    m.put("lastAccess", ColumnKind.INSTANT);
    return m;
  }

  // ------------------------------------------------------------------ execution

  /** Runs a grid request over a query whose output columns are {@code columns}. */
  private static Page page(
      Database db, Sql rows, Map<String, ColumnKind> columns, String key, GridRequest request) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    if (r.groupBy() != null && !r.groupBy().isEmpty()) {
      throw new IllegalArgumentException("this grid cannot be grouped");
    }
    try (Connection c = db.dataSource().getConnection()) {
      DSLContext dsl = DSL.using(c, SQLDialect.H2);
      Table<?> table = DSL.table("(" + rows.text() + ")", rows.args().toArray()).as("g");
      List<GridColumn> cols = new ArrayList<>();
      columns.forEach(
          (name, kind) ->
              cols.add(new GridColumn(name, column(name), kind, true, false, List.of())));
      var translated =
          GridQueryTranslator.over(dsl, table, cols, List.of(column(key))).translate(r);
      List<Map<String, Object>> page = new ArrayList<>();
      for (Record rec : translated.rows().fetch()) {
        page.add(new LinkedHashMap<>(rec.intoMap()));
      }
      long lastRow = ((Number) translated.count().fetch().get(0).get(0)).longValue();
      return new Page(page, lastRow);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read file statistics", e);
    }
  }

  private static Field<Object> column(String name) {
    return DSL.field(DSL.name("g", name));
  }

  private static List<Map<String, Object>> rows(Database db, Sql sql) {
    return read(
        db,
        sql,
        rs -> {
          int n = rs.getMetaData().getColumnCount();
          List<Map<String, Object>> out = new ArrayList<>();
          while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= n; i++) {
              row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
            }
            out.add(row);
          }
          return out;
        });
  }

  @FunctionalInterface
  private interface Reader<T> {
    T read(ResultSet rs) throws SQLException;
  }

  private static <T> T read(Database db, Sql sql, Reader<T> reader) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql.text())) {
      for (int i = 0; i < sql.args().size(); i++) {
        ps.setObject(i + 1, sql.args().get(i));
      }
      try (ResultSet rs = ps.executeQuery()) {
        return reader.read(rs);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read file statistics", e);
    }
  }
}
