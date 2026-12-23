package ccsa.store;

import ccsa.core.schema.ColumnKind;
import ccsa.store.grid.BadGridRequestException;
import ccsa.store.grid.GridColumn;
import ccsa.store.grid.GridQueryTranslator;
import ccsa.store.grid.GridRequest;
import ccsa.store.grid.GridRequest.Filter;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.Table;
import org.jooq.impl.DSL;

/**
 * Pattern statistics (E17) grouped by any combination of whitelisted dimensions, computed from
 * {@code tool_call_match} with the metric definitions of the {@code pattern_stat} view. Dimension
 * filters (and {@code ts}) restrict the calls; metric filters restrict the aggregated rows.
 *
 * <p>All SQL text is fixed here; a request only selects among it and provides bind values.
 */
public final class PatternStatsQuery {

  /** Days covered by the {@code daily} array of a row. */
  public static final int DAILY_DAYS = 30;

  /** A group-by key: its column in the fact table, and the name of the value in a row. */
  private record Dimension(String column, String output) {}

  private static final Map<String, Dimension> DIMENSIONS = dimensions();

  /** The aggregate of one metric over the fact table, and its kind. */
  private record Metric(String sql, ColumnKind kind) {}

  private static final Map<String, Metric> METRICS = metrics();

  /**
   * One row per (match, call). The retry flag follows the {@code pattern_stat} view: one of the 3
   * previous calls of the session and agent was a failed call of the same pattern.
   */
  private static final String FACT =
      "(SELECT x.*, CASE WHEN x.seq - MAX(CASE WHEN x.is_error THEN x.seq END) OVER ("
          + "PARTITION BY x.pattern_id, x.session, x.agent_id ORDER BY x.seq"
          + " ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) <= 3 THEN 1 ELSE 0 END AS retry"
          + " FROM (SELECT t.id AS call_id, m.pattern_id, p.name AS pattern, g.name AS pattern_group, t.tool,"
          + " s.project, t.session_id AS session, t.agent_id, q.model,"
          + " CASE WHEN t.agent_id IS NULL THEN 'main' ELSE 'sub' END AS agent,"
          + " CAST(CAST(t.ts AS DATE) AS VARCHAR) AS d,"
          + " CAST(CAST(DATE_TRUNC(ISO_WEEK, t.ts) AS DATE) AS VARCHAR) AS w,"
          + " t.ts, t.is_error, t.status, t.latency_ms, t.result_bytes, q.seq, q.token_share"
          + " FROM tool_call_match m"
          + " JOIN tool_call t ON t.id = m.tool_call_id"
          + " JOIN tool_call_sequence q ON q.tool_call_id = t.id"
          + " JOIN pattern p ON p.id = m.pattern_id"
          + " LEFT JOIN pattern_group g ON g.id = p.group_id"
          + " JOIN session s ON s.session_id = t.session_id) x)";

  private PatternStatsQuery() {}

  /** A page of rows and the number of rows of the whole result. */
  public record Page(List<Map<String, Object>> rows, long lastRow) {}

  /**
   * One row per combination of the group-by values. Each row holds the key values, the metrics and
   * {@code daily}: calls per day, oldest first, for the {@value #DAILY_DAYS} days that end on the
   * day of the latest stored tool call.
   *
   * @throws BadGridRequestException if the request names unknown or repeated columns
   */
  public static Page query(Database db, List<String> groupBy, GridRequest request) {
    if (groupBy.isEmpty()) {
      throw new BadGridRequestException("groupBy must name at least one column");
    }
    List<Dimension> keys = new ArrayList<>();
    for (String id : groupBy) {
      Dimension d = DIMENSIONS.get(id);
      if (d == null) {
        throw new BadGridRequestException("unknown groupBy column: " + id);
      }
      if (keys.contains(d)) {
        throw new BadGridRequestException("duplicate groupBy column: " + id);
      }
      keys.add(d);
    }
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    Map<String, Filter> callFilters = new LinkedHashMap<>();
    Map<String, Filter> rowFilters = new LinkedHashMap<>();
    if (r.filterModel() != null) {
      r.filterModel()
          .forEach((id, f) -> (METRICS.containsKey(id) ? rowFilters : callFilters).put(id, f));
    }

    try (Connection c = db.dataSource().getConnection()) {
      DSLContext dsl = DSL.using(c, SQLDialect.H2);
      Table<?> fact = DSL.table(FACT).as("f");
      Condition where = factTranslator(dsl, fact).condition(callFilters);

      List<Field<Object>> groupFields = new ArrayList<>();
      List<Field<?>> selects = new ArrayList<>();
      List<GridColumn> columns = new ArrayList<>();
      List<Field<Object>> rowKeys = new ArrayList<>();
      for (Dimension d : keys) {
        Field<Object> in = field(d.column());
        groupFields.add(in);
        selects.add(in.as(d.output()));
        Field<Object> out = column(d.output());
        rowKeys.add(out);
        columns.add(new GridColumn(d.output(), out, ColumnKind.STRING, true, false, List.of()));
      }
      if (groupBy.contains("pattern")) {
        selects.add(DSL.field("MAX(pattern_id)").as("patternId"));
        columns.add(
            new GridColumn(
                "patternId", column("patternId"), ColumnKind.LONG, false, false, List.of()));
      }
      METRICS.forEach(
          (name, metric) -> {
            selects.add(DSL.field(metric.sql()).as(name));
            columns.add(new GridColumn(name, column(name), metric.kind(), true, false, List.of()));
          });
      Table<?> grouped =
          dsl.select(selects).from(fact).where(where).groupBy(groupFields).asTable("a");
      var translated =
          GridQueryTranslator.over(dsl, grouped, columns, rowKeys)
              .translate(
                  new GridRequest(r.startRow(), r.endRow(), r.sortModel(), rowFilters, null));

      List<Map<String, Object>> page = new ArrayList<>();
      for (Record rec : translated.rows().fetch()) {
        page.add(new LinkedHashMap<>(rec.intoMap()));
      }
      // Unfiltered requests by pattern or group read the daily counts from pattern_stat_day, which
      // holds the same calls per pattern, project and day; the fact table is not scanned for them.
      boolean fromDays =
          callFilters.isEmpty()
              && keys.stream()
                  .allMatch(
                      d -> d.column().equals("pattern") || d.column().equals("pattern_group"));
      addDaily(dsl, fact, where, keys, page, fromDays);
      // A page shorter than its block ends the result, so the total follows from it; the count
      // query would aggregate every match again. An empty page past the first row says nothing
      // about the total, so it still counts.
      int start = r.startRow() == null ? 0 : r.startRow();
      int block =
          (r.endRow() == null ? start + GridQueryTranslator.DEFAULT_BLOCK_SIZE : r.endRow())
              - start;
      boolean complete = page.size() < block && (start == 0 || !page.isEmpty());
      long lastRow =
          complete
              ? start + page.size()
              : ((Number) translated.count().fetch().get(0).get(0)).longValue();
      return new Page(page, lastRow);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read pattern statistics", e);
    }
  }

  /**
   * The condition on {@code tool_call} that keeps the calls counted in the statistics rows these
   * dimension filters (and {@code ts}) select: matched calls only, as in {@link #query}.
   *
   * @param callId the id column of {@code tool_call}
   * @throws BadGridRequestException if a filter names something else
   */
  public static Condition matchedCalls(
      DSLContext dsl, Field<Object> callId, Map<String, Filter> filters) {
    Table<?> fact = DSL.table(FACT).as("f");
    return callId.in(
        dsl.select(field("call_id"))
            .from(fact)
            .where(factTranslator(dsl, fact).condition(filters)));
  }

  /**
   * The time series of one pattern: calls, errors, error rate and latency percentiles per day or
   * per ISO week (dated by its Monday), oldest first.
   */
  public static List<Map<String, Object>> series(Database db, long patternId, String bucket) {
    if (!"day".equals(bucket) && !"week".equals(bucket)) {
      throw new BadGridRequestException("bucket must be day or week");
    }
    Field<Object> key = field(DIMENSIONS.get(bucket).column());
    try (Connection c = db.dataSource().getConnection()) {
      DSLContext dsl = DSL.using(c, SQLDialect.H2);
      List<Field<?>> selects = new ArrayList<>();
      selects.add(key.as("bucket"));
      for (String name : List.of("calls", "errors", "errorRate", "latencyP50", "latencyP95")) {
        selects.add(DSL.field(METRICS.get(name).sql()).as(name));
      }
      List<Map<String, Object>> out = new ArrayList<>();
      for (Record rec :
          dsl.select(selects)
              .from(DSL.table(FACT).as("f"))
              .where(field("pattern_id").eq(patternId).and(key.isNotNull()))
              .groupBy(key)
              .orderBy(key)
              .fetch()) {
        out.add(rec.intoMap());
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read pattern series", e);
    }
  }

  private static void addDaily(
      DSLContext dsl,
      Table<?> fact,
      Condition where,
      List<Dimension> keys,
      List<Map<String, Object>> page,
      boolean fromDays) {
    if (page.isEmpty()) {
      return;
    }
    Map<List<Object>, long[]> daily = new LinkedHashMap<>();
    for (Map<String, Object> row : page) {
      long[] days = new long[DAILY_DAYS];
      List<Object> key = new ArrayList<>();
      keys.forEach(d -> key.add(row.get(d.output())));
      daily.put(key, days);
      row.put("daily", days);
    }
    OffsetDateTime latest =
        dsl.resultQuery("SELECT MAX(ts) FROM tool_call").fetchOne(0, OffsetDateTime.class);
    if (latest == null) {
      return;
    }
    LocalDate first = latest.toLocalDate().minusDays(DAILY_DAYS - 1L);
    List<Object[]> rows = new ArrayList<>();
    if (fromDays) {
      // pattern_stat_day has no session project, so only the pattern and group keys take this path.
      List<String> selects = new ArrayList<>();
      List<String> groups = new ArrayList<>();
      for (int k = 0; k < keys.size(); k++) {
        String expr = keys.get(k).column().equals("pattern") ? "p.name" : "g.name";
        selects.add(expr + " AS k" + k);
        groups.add(expr);
      }
      String sql =
          "SELECT "
              + String.join(", ", selects)
              + ", CAST(sd.\"day\" AS VARCHAR) AS d, SUM(sd.calls) AS n"
              + " FROM pattern_stat_day sd JOIN pattern p ON p.id = sd.pattern_id"
              + " LEFT JOIN pattern_group g ON g.id = p.group_id"
              + " WHERE sd.\"day\" >= ? GROUP BY "
              + String.join(", ", groups)
              + ", sd.\"day\"";
      for (Record rec : dsl.resultQuery(sql, first).fetch()) {
        rows.add(rec.intoArray());
      }
    } else {
      List<Field<?>> fields = new ArrayList<>();
      keys.forEach(d -> fields.add(field(d.column())));
      fields.add(field("d"));
      List<Field<?>> selects = new ArrayList<>(fields);
      selects.add(DSL.count());
      for (Record rec :
          dsl.select(selects)
              .from(fact)
              .where(where.and(field("d").cast(String.class).ge(first.toString())))
              .groupBy(fields)
              .fetch()) {
        rows.add(rec.intoArray());
      }
    }
    for (Object[] values : rows) {
      long[] days = daily.get(Arrays.asList(Arrays.copyOf(values, keys.size())));
      if (days == null) {
        continue; // a group outside the requested page
      }
      int i =
          (int) (LocalDate.parse((String) values[keys.size()]).toEpochDay() - first.toEpochDay());
      if (i >= 0 && i < DAILY_DAYS) {
        days[i] = ((Number) values[keys.size() + 1]).longValue();
      }
    }
  }

  /** The filterable columns of the calls: the dimensions and the timestamp. */
  private static GridQueryTranslator factTranslator(DSLContext dsl, Table<?> fact) {
    List<GridColumn> columns = new ArrayList<>();
    DIMENSIONS
        .values()
        .forEach(
            d ->
                columns.add(
                    new GridColumn(
                        d.output(),
                        field(d.column()),
                        ColumnKind.STRING,
                        false,
                        false,
                        List.of())));
    columns.add(new GridColumn("ts", field("ts"), ColumnKind.INSTANT, false, false, List.of()));
    return GridQueryTranslator.over(dsl, fact, columns, List.of());
  }

  private static Field<Object> field(String column) {
    return DSL.field(DSL.unquotedName(column));
  }

  private static Field<Object> column(String name) {
    return DSL.field(DSL.name("a", name));
  }

  private static Map<String, Dimension> dimensions() {
    Map<String, Dimension> m = new LinkedHashMap<>();
    m.put("pattern", new Dimension("pattern", "pattern"));
    m.put("group", new Dimension("pattern_group", "group"));
    m.put("tool", new Dimension("tool", "tool"));
    m.put("project", new Dimension("project", "project"));
    m.put("session", new Dimension("session", "session"));
    m.put("model", new Dimension("model", "model"));
    m.put("agent", new Dimension("agent", "agent"));
    m.put("day", new Dimension("d", "day"));
    m.put("week", new Dimension("w", "week"));
    return m;
  }

  private static Map<String, Metric> metrics() {
    String errors = "SUM(CASE WHEN is_error THEN 1 ELSE 0 END)";
    Map<String, Metric> m = new LinkedHashMap<>();
    m.put("calls", new Metric("COUNT(*)", ColumnKind.LONG));
    m.put("sessions", new Metric("COUNT(DISTINCT session)", ColumnKind.LONG));
    m.put("errors", new Metric(errors, ColumnKind.LONG));
    m.put(
        "errorRate",
        new Metric("CAST(" + errors + " AS DOUBLE PRECISION) / COUNT(*)", ColumnKind.DOUBLE));
    m.put(
        "interrupted",
        new Metric("SUM(CASE WHEN status = 'INTERRUPTED' THEN 1 ELSE 0 END)", ColumnKind.LONG));
    m.put("latencyP50", percentile("0.5", "latency_ms"));
    m.put("latencyP95", percentile("0.95", "latency_ms"));
    m.put("bytesAvg", new Metric("AVG(CAST(result_bytes AS DOUBLE PRECISION))", ColumnKind.DOUBLE));
    m.put("bytesP95", percentile("0.95", "result_bytes"));
    m.put("attributedTokensEstimate", new Metric("SUM(token_share)", ColumnKind.DOUBLE));
    m.put("retries", new Metric("SUM(retry)", ColumnKind.LONG));
    m.put("firstSeen", new Metric("MIN(ts)", ColumnKind.INSTANT));
    m.put("lastSeen", new Metric("MAX(ts)", ColumnKind.INSTANT));
    return m;
  }

  private static Metric percentile(String fraction, String column) {
    return new Metric(
        "PERCENTILE_CONT(" + fraction + ") WITHIN GROUP (ORDER BY " + column + ")",
        ColumnKind.DOUBLE);
  }
}
