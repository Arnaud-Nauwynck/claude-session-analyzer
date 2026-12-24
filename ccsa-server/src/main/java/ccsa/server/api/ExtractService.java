package ccsa.server.api;

import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.RowSchema;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.PatternStatsQuery;
import ccsa.store.grid.GridColumn;
import ccsa.store.grid.GridQueryTranslator;
import ccsa.store.grid.GridRequest;
import ccsa.store.grid.GridRequest.Filter;
import ccsa.store.grid.GridRowCounter;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.jooq.Condition;
import org.jooq.Cursor;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSON;
import org.jooq.ResultQuery;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads extract rows from the store through the grid translator, as maps keyed by camelCase column
 * name, with display redaction applied to text values.
 */
@Service
public class ExtractService {

  /** Most rows returned for one session and extract (the timeline-style cap of the REST API). */
  public static final int SESSION_ROW_CAP = 50_000;

  /** Rows fetched per translator call when reading a whole session. */
  static final int PAGE = GridQueryTranslator.MAX_BLOCK_SIZE;

  /** JDBC fetch size of a streaming export: rows held in memory at a time. */
  static final int EXPORT_FETCH_SIZE = 500;

  /** Starts the filter ids that select E03 rows by pattern statistics dimensions. */
  static final String STATS_PREFIX = "stats.";

  private final Database db;
  private final RedactionService redaction;
  private final Map<String, GridQueryTranslator> translators = new ConcurrentHashMap<>();

  private final GridRowCounter counter = new GridRowCounter();

  public ExtractService(Database db, RedactionService redaction) {
    this.db = db;
    this.redaction = redaction;
  }

  /**
   * One page of grid rows.
   *
   * @param rows the rows of the page, in request order
   * @param lastRow the number of rows the page is drawn from
   */
  public record RowsPage(List<Map<String, Object>> rows, long lastRow) {}

  /**
   * All rows of one extract for one session.
   *
   * @param rows the rows, at most {@link #SESSION_ROW_CAP}
   * @param truncated whether more rows exist than were returned
   */
  public record SessionRows(List<Map<String, Object>> rows, boolean truncated) {}

  /** The catalog entry of an extract id; unknown ids are a 404. */
  public ExtractCatalog.Entry entry(String extractId) {
    return ExtractCatalog.find(extractId)
        .orElseThrow(
            () ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "no stored extract " + extractId));
  }

  /** The column definitions of an extract, in schema order, then its derived columns. */
  public List<ColumnDef> schema(ExtractCatalog.Entry e) {
    List<ColumnDef> columns = new ArrayList<>(RowSchema.of(e.rowType()).columns());
    e.derived().forEach(d -> columns.add(d.column()));
    return List.copyOf(columns);
  }

  /** Runs a grid request against one extract, counting the rows within the request. */
  public RowsPage query(ExtractCatalog.Entry e, GridRequest request) {
    Scoped scoped = statsScope(e, request);
    GridQueryTranslator.Translated tr =
        translator(e).translate(scoped.request(), scoped.condition());
    return new RowsPage(rows(e, tr), count(tr));
  }

  /**
   * One block of a scrolling grid. A block that is not full shows where the rows end. Otherwise
   * {@code lastRow} is a count cached for 30 s per filter, and -1 while it is still running.
   */
  public RowsPage block(ExtractCatalog.Entry e, GridRequest request) {
    Scoped scoped = statsScope(e, request);
    GridQueryTranslator translator = translator(e);
    GridQueryTranslator.Translated tr = translator.translate(scoped.request(), scoped.condition());
    List<Map<String, Object>> rows = rows(e, tr);
    int start = scoped.request().startRow() == null ? 0 : scoped.request().startRow();
    int end =
        scoped.request().endRow() == null
            ? start + GridQueryTranslator.DEFAULT_BLOCK_SIZE
            : scoped.request().endRow();
    if (rows.size() < end - start && (start == 0 || !rows.isEmpty())) {
      return new RowsPage(rows, start + rows.size());
    }
    // The key holds every condition: the filters and group-by, and the statistics filters.
    Object key = List.of(translator.countKey(scoped.request()), scoped.stats());
    long lastRow = counter.lastRow(key, () -> count(tr));
    // A cached count may be older than the rows just read.
    if (lastRow >= 0 && !rows.isEmpty()) {
      lastRow = Math.max(lastRow, start + rows.size());
    }
    return new RowsPage(rows, lastRow);
  }

  /** Stops the row counts still running. */
  @PreDestroy
  void close() {
    counter.close();
  }

  private List<Map<String, Object>> rows(
      ExtractCatalog.Entry e, GridQueryTranslator.Translated tr) {
    Map<String, String> names = namesBySql(e);
    List<Map<String, Object>> rows = new ArrayList<>();
    for (org.jooq.Record r : tr.rows().fetch()) {
      rows.add(toMap(r, names));
    }
    return rows;
  }

  private static long count(GridQueryTranslator.Translated tr) {
    org.jooq.Record count = tr.count().fetchOne();
    return count == null ? 0L : ((Number) count.get(0)).longValue();
  }

  /**
   * The full result set of a grid request, read through a server-side cursor. The query is built
   * eagerly, so a bad request fails before any response bytes are written; the rows are read only
   * when the returned source is run.
   *
   * @param e the extract
   * @param request the filter and sort model; paging and grouping are ignored
   * @return a source that feeds each row, as a map keyed like {@link #query}, to a sink
   */
  public RowSource export(ExtractCatalog.Entry e, GridRequest request) {
    Scoped scoped = statsScope(e, request);
    ResultQuery<?> query = translator(e).allRows(scoped.request(), scoped.condition());
    Map<String, String> names = namesBySql(e);
    return sink -> {
      try (Cursor<?> cursor = query.fetchSize(EXPORT_FETCH_SIZE).fetchLazy()) {
        for (org.jooq.Record r : cursor) {
          sink.accept(toMap(r, names));
        }
      }
    };
  }

  /** A request without its statistics filters, those filters, and the condition they make. */
  private record Scoped(GridRequest request, Map<String, Filter> stats, Condition condition) {}

  /**
   * Takes the {@value #STATS_PREFIX} filters out of an E03 request. They name the dimensions of the
   * pattern statistics, several of which are not columns of the tool calls, and restrict the calls
   * to those counted in the statistics rows with these values. Other extracts have no such filters:
   * there they stay in the request, which rejects them as unknown columns.
   */
  private Scoped statsScope(ExtractCatalog.Entry e, GridRequest request) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    Map<String, Filter> columns = new LinkedHashMap<>();
    Map<String, Filter> stats = new LinkedHashMap<>();
    if (r.filterModel() != null) {
      r.filterModel()
          .forEach(
              (id, f) -> {
                if (e.id().equals("E03") && id.startsWith(STATS_PREFIX)) {
                  stats.put(id.substring(STATS_PREFIX.length()), f);
                } else {
                  columns.put(id, f);
                }
              });
    }
    if (stats.isEmpty()) {
      return new Scoped(r, stats, DSL.noCondition());
    }
    return new Scoped(
        new GridRequest(r.startRow(), r.endRow(), r.sortModel(), columns, r.groupBy()),
        stats,
        PatternStatsQuery.matchedCalls(
            dsl(), DSL.field(DSL.name("TOOL_CALL", "ID"), Object.class), stats));
  }

  /** Feeds every row of an export, one at a time, to a sink. */
  @FunctionalInterface
  public interface RowSource {
    void forEachRow(Consumer<Map<String, Object>> sink);
  }

  /** The distinct values of a filterable column, for a multi-select filter. */
  public List<String> values(ExtractCatalog.Entry e, String colId, String q) {
    return translator(e).distinctValues(colId, q);
  }

  /**
   * All rows of one extract for one session, read in pages up to {@link #SESSION_ROW_CAP}.
   *
   * @param includeSubagents whether rows of subagents are kept
   */
  public SessionRows sessionRows(
      ExtractCatalog.Entry e, String sessionId, boolean includeSubagents) {
    Map<String, Filter> filters = new LinkedHashMap<>();
    filters.put("sessionId", textEquals(sessionId));
    List<Map<String, Object>> out = new ArrayList<>();
    long lastRow = 0L;
    int start = 0;
    while (true) {
      GridRequest page =
          new GridRequest(start, start + PAGE, null, scope(e, filters, includeSubagents), null);
      RowsPage p = query(e, page);
      out.addAll(p.rows());
      lastRow = p.lastRow();
      if (p.rows().size() < PAGE || out.size() >= SESSION_ROW_CAP) {
        break;
      }
      start += PAGE;
    }
    if (out.size() > SESSION_ROW_CAP) {
      out = out.subList(0, SESSION_ROW_CAP);
    }
    return new SessionRows(out, lastRow > out.size());
  }

  /** The number of stored rows of each served extract for one session. */
  public Map<String, Long> rowCounts(String sessionId) {
    DSLContext dsl = dsl();
    Map<String, Long> out = new LinkedHashMap<>();
    for (ExtractCatalog.Entry e : ExtractCatalog.all()) {
      int n =
          dsl.fetchCount(
              DSL.table(DSL.name(e.table().toUpperCase(Locale.ROOT))),
              DSL.field(DSL.name("SESSION_ID")).eq(sessionId));
      out.put(e.id(), (long) n);
    }
    return out;
  }

  /**
   * A grid filter on the session id column.
   *
   * @return the filter model with the session filter
   */
  static Filter textEquals(String value) {
    return new Filter("text", "equals", value, null, null, null, null, null, null);
  }

  /**
   * Adds the subagent filter when subagent rows are excluded and the extract has an agent column.
   */
  static Map<String, Filter> scope(
      ExtractCatalog.Entry e, Map<String, Filter> filters, boolean includeSubagents) {
    Map<String, Filter> out = new LinkedHashMap<>(filters);
    boolean hasAgent = RowSchema.of(e.rowType()).column("agentId").isPresent();
    if (!includeSubagents && hasAgent) {
      Filter mainOnly = new Filter("text", "blank", null, null, null, null, null, null, null);
      Filter existing = out.get("agentId");
      out.put(
          "agentId",
          existing == null
              ? mainOnly
              : new Filter(
                  null, null, null, null, null, null, null, "AND", List.of(existing, mainOnly)));
    }
    return out;
  }

  /** The grid request for a whole extract, with subagent rows kept or dropped. */
  public static GridRequest withSubagentScope(
      ExtractCatalog.Entry e, GridRequest request, boolean includeSubagents) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    Map<String, Filter> base = r.filterModel() == null ? Map.of() : r.filterModel();
    return new GridRequest(
        r.startRow(), r.endRow(), r.sortModel(), scope(e, base, includeSubagents), r.groupBy());
  }

  private GridQueryTranslator translator(ExtractCatalog.Entry e) {
    return translators.computeIfAbsent(
        e.id(),
        k ->
            new GridQueryTranslator(
                dsl(),
                e.rowType(),
                e.table(),
                e.keys(),
                e.derived().stream().map(ExtractService::gridColumn).toList()));
  }

  private static GridColumn gridColumn(ExtractCatalog.Derived d) {
    ColumnDef c = d.column();
    return new GridColumn(
        c.name(),
        DSL.field(d.sql(), Object.class),
        c.kind(),
        c.sortable(),
        c.groupable(),
        c.aggregations());
  }

  private DSLContext dsl() {
    return DSL.using(db.dataSource(), SQLDialect.H2);
  }

  private static Map<String, String> namesBySql(ExtractCatalog.Entry e) {
    Map<String, String> m = new HashMap<>();
    for (ColumnDef c : RowSchema.of(e.rowType()).columns()) {
      m.put(c.sqlName().toLowerCase(Locale.ROOT), c.name());
    }
    return m;
  }

  private Map<String, Object> toMap(org.jooq.Record r, Map<String, String> names) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Field<?> f : r.fields()) {
      String sql = f.getName().toLowerCase(Locale.ROOT);
      String key = names.getOrDefault(sql, f.getName());
      out.put(key, value(key, r.get(f)));
    }
    return out;
  }

  /** A value as it leaves the server: JDBC types converted, text redacted unless it is an id. */
  Object value(String key, Object v) {
    if (v == null) {
      return null;
    }
    if (v instanceof String s) {
      return isIdentifier(key) ? s : redaction.apply(s);
    }
    if (v instanceof Clob c) {
      try {
        return value(key, c.getSubString(1, (int) c.length()));
      } catch (SQLException e) {
        throw new IllegalStateException("cannot read column " + key, e);
      }
    }
    if (v instanceof JSON j) {
      return redaction.apply(j.data());
    }
    if (v instanceof byte[] json) {
      // The grid reads columns as plain objects, and H2 returns a JSON column that way as the UTF-8
      // bytes of its text. No extract table has a binary column.
      return redaction.apply(new String(json, StandardCharsets.UTF_8));
    }
    if (v instanceof OffsetDateTime t) {
      return t.toInstant();
    }
    if (v instanceof Timestamp t) {
      return t.toInstant();
    }
    if (v instanceof java.sql.Array a) {
      // H2 returns SQL ARRAY columns (e.g. models, git branches) as JDBC arrays, which Jackson
      // cannot write; unwrap them to the element values.
      try {
        return value(key, a.getArray());
      } catch (SQLException e) {
        throw new IllegalStateException("cannot read column " + key, e);
      }
    }
    if (v instanceof Object[] arr) {
      List<Object> out = new ArrayList<>(arr.length);
      for (Object x : arr) {
        out.add(value(key, x));
      }
      return out;
    }
    return v;
  }

  /** Ids and uuids are kept as they are: masking them would break navigation. */
  private static boolean isIdentifier(String key) {
    return key.equals("id") || key.endsWith("Id") || key.endsWith("Uuid");
  }
}
