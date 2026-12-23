package ccsa.store.grid;

import ccsa.core.schema.Aggregation;
import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.ColumnKind;
import ccsa.core.schema.RowSchema;
import ccsa.store.grid.GridRequest.Filter;
import ccsa.store.grid.GridRequest.SortItem;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.ResultQuery;
import org.jooq.SortField;
import org.jooq.Table;
import org.jooq.impl.DSL;

/**
 * Translates an AG Grid infinite-row-model request into jOOQ queries over one extract table.
 *
 * <p>Rules (PRD, "Translator rules"):
 *
 * <ul>
 *   <li>Columns come from the row record's {@link RowSchema}, plus the explicit extra columns of
 *       the view. An unknown {@code colId} or {@code groupBy} is a {@link BadGridRequestException}.
 *   <li>Only jOOQ fields and bind values reach the SQL; no text from the request is concatenated.
 *   <li>Sorting ends with the table's key columns, so paging is deterministic. Nulls sort last in
 *       both directions.
 *   <li>Text filters compare case-insensitively, with null read as the empty string. Number and
 *       date comparisons never match null, except for {@code blank} and {@code notBlank}. Dates
 *       compare by UTC day.
 *   <li>A multi filter with an empty value list matches nothing. On a string array column it
 *       matches the rows whose array holds any of the values; a null value matches empty arrays.
 *   <li>{@code groupBy} runs {@code GROUP BY} over the declared aggregations. The output has one
 *       column per group key, one per declared aggregation named {@code <colId>_<agg>} (lower
 *       case), and {@code count}. Sort keys must be group keys or those output names.
 * </ul>
 *
 * <p>Not implemented here: the keyset pagination used beyond 100k rows, and the {@code lastRow}
 * count cache (see {@link GridRowCounter}).
 */
public final class GridQueryTranslator {

  /** Block size when a request gives no {@code endRow}. */
  public static final int DEFAULT_BLOCK_SIZE = 100;

  /** Largest block a single request may return. */
  public static final int MAX_BLOCK_SIZE = 1000;

  /** Longest regex accepted by the regex text filter. */
  public static final int MAX_REGEX_LENGTH = 256;

  /** Largest number of values returned by {@link #distinctValues}. */
  public static final int DISTINCT_LIMIT = 1000;

  /** Output name of the row count in grouped views. */
  public static final String COUNT_ALIAS = "count";

  /** SQL column names stored in lower case because the migration quotes them. */
  private static final java.util.Set<String> QUOTED_LOWER_COLUMNS = java.util.Set.of("end");

  /** The aggregate that a grouped view and its sort keys use for the percentile. */
  private static final BigDecimal P95 = new BigDecimal("0.95");

  private static final char LIKE_ESCAPE = '\\';

  private final DSLContext dsl;
  private final String tableName;
  private final Table<?> table;
  private final Map<String, GridColumn> columns;
  private final List<Field<Object>> keyFields;

  /**
   * Creates a translator for one table.
   *
   * @param dsl the jOOQ context (dialect H2)
   * @param rowType the extract row record; its components define the columns
   * @param tableName the SQL table holding the rows, in lower case as in the migrations
   * @param keyColumns the SQL names of the unique key, used as the final sort tie-break; they are
   *     fixed by the developer, not taken from requests
   * @param extraColumns view-specific columns, added after the schema columns
   * @throws IllegalArgumentException if a column id repeats or an aggregation does not fit its
   *     column kind
   */
  public GridQueryTranslator(
      DSLContext dsl,
      Class<? extends java.lang.Record> rowType,
      String tableName,
      List<String> keyColumns,
      List<GridColumn> extraColumns) {
    this.dsl = dsl;
    this.tableName = tableName;
    this.table = DSL.table(DSL.name(upper(tableName)));
    Map<String, GridColumn> cols = new LinkedHashMap<>();
    for (ColumnDef def : RowSchema.of(rowType).columns()) {
      cols.put(
          def.name(),
          new GridColumn(
              def.name(),
              sqlColumn(def.sqlName()),
              def.kind(),
              def.sortable(),
              def.groupable(),
              def.aggregations()));
    }
    for (GridColumn extra : extraColumns) {
      if (cols.put(extra.colId(), extra) != null) {
        throw new IllegalArgumentException("duplicate grid column " + extra.colId());
      }
    }
    for (GridColumn c : cols.values()) {
      for (Aggregation agg : c.aggregations()) {
        if (needsNumeric(agg) && !isNumeric(c.kind())) {
          throw new IllegalArgumentException(
              agg + " needs a numeric column, not " + c.colId() + " (" + c.kind() + ")");
        }
      }
    }
    this.columns = Collections.unmodifiableMap(cols);
    this.keyFields = keyColumns.stream().map(this::sqlColumn).toList();
  }

  /** Convenience constructor without extra columns. */
  public static GridQueryTranslator of(
      DSLContext dsl,
      Class<? extends java.lang.Record> rowType,
      String tableName,
      List<String> keyColumns) {
    return new GridQueryTranslator(dsl, rowType, tableName, keyColumns, List.of());
  }

  /** The column ids the translator accepts, in schema order. */
  public List<String> columnIds() {
    return List.copyOf(columns.keySet());
  }

  /** The column with the given id; unknown ids are a {@link BadGridRequestException}. */
  public GridColumn column(String colId) {
    GridColumn c = colId == null ? null : columns.get(colId);
    if (c == null) {
      throw new BadGridRequestException("unknown column: " + colId);
    }
    return c;
  }

  private GridQueryTranslator(
      DSLContext dsl, Table<?> table, List<GridColumn> cols, List<Field<Object>> keys) {
    this.dsl = dsl;
    this.tableName = table.getName();
    this.table = table;
    Map<String, GridColumn> byId = new LinkedHashMap<>();
    cols.forEach(c -> byId.put(c.colId(), c));
    this.columns = Collections.unmodifiableMap(byId);
    this.keyFields = List.copyOf(keys);
  }

  /**
   * A translator over a derived table, such as an aggregated view.
   *
   * @param table the table the columns' fields belong to
   * @param columns the whitelisted columns
   * @param keys the unique key of a row, used as the final sort tie-break
   */
  public static GridQueryTranslator over(
      DSLContext dsl, Table<?> table, List<GridColumn> columns, List<Field<Object>> keys) {
    return new GridQueryTranslator(dsl, table, columns, keys);
  }

  /** The condition of a filter model alone, for a query the caller builds. */
  public Condition condition(Map<String, Filter> filterModel) {
    return filters(filterModel);
  }

  /**
   * The queries for one request.
   *
   * @param rows the page of rows; the grouped form when {@code groupBy} is set
   * @param count the number of rows the page is drawn from, for {@code lastRow}
   */
  public record Translated(ResultQuery<?> rows, ResultQuery<?> count) {}

  /**
   * Translates a request. Nothing runs against the database here.
   *
   * @throws BadGridRequestException if the request names unknown columns or is malformed
   */
  public Translated translate(GridRequest request) {
    return translate(request, DSL.noCondition());
  }

  /** As {@link #translate(GridRequest)}, over the rows that also meet the caller's condition. */
  public Translated translate(GridRequest request, Condition extra) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    int start = r.startRow() == null ? 0 : r.startRow();
    if (start < 0) {
      throw new BadGridRequestException("startRow must not be negative");
    }
    int end = r.endRow() == null ? start + DEFAULT_BLOCK_SIZE : r.endRow();
    if (end <= start) {
      throw new BadGridRequestException("endRow must be greater than startRow");
    }
    if (end - start > MAX_BLOCK_SIZE) {
      throw new BadGridRequestException("at most " + MAX_BLOCK_SIZE + " rows per request");
    }
    Condition where = filters(r.filterModel()).and(extra);
    List<String> groupBy = r.groupBy() == null ? List.of() : r.groupBy();
    if (groupBy.isEmpty()) {
      return plain(r, where, start, end - start);
    }
    return grouped(r, groupBy, where, start, end - start);
  }

  /**
   * The distinct values of a column, most frequent first, then by value. Nulls are left out.
   *
   * @param colId the column id; it must be filterable
   * @param q an optional case-insensitive substring to match
   */
  public List<String> distinctValues(String colId, String q) {
    GridColumn c = column(colId);
    requireFilterable(c);
    if (c.kind() == ColumnKind.STRING_ARRAY) {
      return distinctElements(c, q);
    }
    Field<String> value = c.field().cast(String.class);
    Condition where = value.isNotNull();
    if (q != null && !q.isEmpty()) {
      String needle = "%" + escapeLike(q.toLowerCase(Locale.ROOT)) + "%";
      where = where.and(DSL.lower(value).like(needle, LIKE_ESCAPE));
    }
    return dsl.select(value)
        .from(table)
        .where(where)
        .groupBy(value)
        .orderBy(DSL.count().desc(), value.asc())
        .limit(DISTINCT_LIMIT)
        .fetch(value);
  }

  /** The distinct elements of an array column, most frequent first, then by value. */
  private List<String> distinctElements(GridColumn c, String q) {
    String needle = q == null ? "" : q.toLowerCase(Locale.ROOT);
    Map<String, Long> counts = new HashMap<>();
    // One row per distinct array, so the elements are counted here and not row by row.
    var arrays = dsl.select(c.field(), DSL.count()).from(table).groupBy(c.field()).fetch();
    for (org.jooq.Record r : arrays) {
      long rows = ((Number) r.get(1)).longValue();
      for (Object element : elements(r.get(0))) {
        if (element != null && element.toString().toLowerCase(Locale.ROOT).contains(needle)) {
          counts.merge(element.toString(), rows, Long::sum);
        }
      }
    }
    return counts.entrySet().stream()
        .sorted(
            Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey()))
        .limit(DISTINCT_LIMIT)
        .map(Map.Entry::getKey)
        .toList();
  }

  private static Object[] elements(Object array) {
    if (array instanceof java.sql.Array a) {
      try {
        return (Object[]) a.getArray();
      } catch (SQLException e) {
        throw new IllegalStateException("cannot read an array column", e);
      }
    }
    return array instanceof Object[] values ? values : new Object[0];
  }

  /**
   * A key for caching the row count of a request: the table, the filters and the group-by list.
   * Paging and sorting are left out, as they do not change the count.
   */
  public Object countKey(GridRequest request) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    Map<String, Filter> filters = r.filterModel() == null ? Map.of() : r.filterModel();
    List<String> groupBy = r.groupBy() == null ? List.of() : List.copyOf(r.groupBy());
    return List.of(tableName, filters, groupBy);
  }

  // ------------------------------------------------------------------ queries

  /**
   * The unpaged query for a whole filtered and sorted result set, for streaming exports. Group-by
   * and paging fields of the request are ignored.
   *
   * @throws BadGridRequestException if the request names unknown columns or filters
   */
  public ResultQuery<?> allRows(GridRequest request) {
    return allRows(request, DSL.noCondition());
  }

  /** As {@link #allRows(GridRequest)}, over the rows that also meet the caller's condition. */
  public ResultQuery<?> allRows(GridRequest request, Condition extra) {
    GridRequest r = request == null ? GridRequest.EMPTY : request;
    Condition where = filters(r.filterModel()).and(extra);
    return plainSelect(r, where, null, null);
  }

  private Translated plain(GridRequest r, Condition where, int offset, int limit) {
    ResultQuery<?> rows = plainSelect(r, where, offset, limit);
    ResultQuery<?> count = dsl.selectCount().from(table).where(where);
    return new Translated(rows, count);
  }

  /** The plain select; a null {@code limit} leaves the result unpaged. */
  private ResultQuery<?> plainSelect(
      GridRequest r, Condition where, Integer offset, Integer limit) {
    List<Field<Object>> selects = new ArrayList<>();
    Map<String, Field<Object>> sortTargets = new LinkedHashMap<>();
    for (GridColumn c : columns.values()) {
      selects.add(c.field().as(c.colId()));
      if (c.sortable()) {
        sortTargets.put(c.colId(), c.field());
      }
    }
    List<SortField<?>> orders = sortFields(r.sortModel(), sortTargets);
    for (Field<Object> key : keyFields) {
      orders.add(key.asc().nullsLast());
    }
    var step = dsl.select(selects).from(table).where(where).orderBy(orders);
    if (limit == null) {
      return step;
    }
    return step.limit(limit).offset(offset == null ? 0 : offset);
  }

  private Translated grouped(
      GridRequest r, List<String> groupBy, Condition where, int offset, int limit) {
    List<GridColumn> keys = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (String colId : groupBy) {
      GridColumn c = column(colId);
      if (!c.groupable()) {
        throw new BadGridRequestException("column is not groupable: " + colId);
      }
      if (!seen.add(colId)) {
        throw new BadGridRequestException("duplicate groupBy column: " + colId);
      }
      keys.add(c);
    }

    List<Field<Object>> selects = new ArrayList<>();
    Map<String, Field<Object>> sortTargets = new LinkedHashMap<>();
    List<Field<Object>> groupFields = new ArrayList<>();
    for (GridColumn k : keys) {
      selects.add(k.field().as(k.colId()));
      groupFields.add(k.field());
      sortTargets.put(k.colId(), k.field());
    }
    for (GridColumn c : columns.values()) {
      for (Aggregation agg : c.aggregations()) {
        String alias = aggAlias(c.colId(), agg);
        Field<Object> expr = aggregate(c, agg);
        selects.add(expr.as(alias));
        sortTargets.put(alias, expr);
      }
    }
    Field<Object> countExpr = obj(DSL.count());
    selects.add(countExpr.as(COUNT_ALIAS));
    sortTargets.put(COUNT_ALIAS, countExpr);

    List<SortField<?>> orders = sortFields(r.sortModel(), sortTargets);
    for (GridColumn k : keys) {
      orders.add(k.field().asc().nullsLast());
    }
    ResultQuery<?> rows =
        dsl.select(selects)
            .from(table)
            .where(where)
            .groupBy(groupFields)
            .orderBy(orders)
            .limit(limit)
            .offset(offset);
    ResultQuery<?> count =
        dsl.selectCount()
            .from(dsl.select(selects).from(table).where(where).groupBy(groupFields).asTable("g"));
    return new Translated(rows, count);
  }

  private Field<Object> aggregate(GridColumn c, Aggregation agg) {
    Field<Object> f = c.field();
    return switch (agg) {
      case SUM -> obj(DSL.sum(number(f)));
      case AVG -> obj(DSL.avg(number(f)));
      case MIN -> obj(DSL.min(f));
      case MAX -> obj(DSL.max(f));
      case COUNT -> obj(DSL.count(f));
      case P95 -> obj(DSL.percentileCont(P95).withinGroupOrderBy(number(f)));
    };
  }

  private static String aggAlias(String colId, Aggregation agg) {
    return colId + "_" + agg.name().toLowerCase(Locale.ROOT);
  }

  private List<SortField<?>> sortFields(
      List<SortItem> sortModel, Map<String, Field<Object>> targets) {
    List<SortField<?>> out = new ArrayList<>();
    if (sortModel == null) {
      return out;
    }
    for (SortItem item : sortModel) {
      if (item == null || item.colId() == null) {
        throw new BadGridRequestException("sort item without colId");
      }
      Field<Object> target = targets.get(item.colId());
      if (target == null) {
        throw new BadGridRequestException("cannot sort by: " + item.colId());
      }
      String dir = item.sort() == null ? "" : item.sort().toLowerCase(Locale.ROOT);
      switch (dir) {
        case "asc" -> out.add(target.asc().nullsLast());
        case "desc" -> out.add(target.desc().nullsLast());
        default -> throw new BadGridRequestException("sort must be asc or desc: " + item.colId());
      }
    }
    return out;
  }

  // ------------------------------------------------------------------ filters

  private Condition filters(Map<String, Filter> model) {
    if (model == null || model.isEmpty()) {
      return DSL.noCondition();
    }
    List<Condition> parts = new ArrayList<>();
    for (Map.Entry<String, Filter> e : model.entrySet()) {
      GridColumn c = column(e.getKey());
      requireFilterable(c);
      parts.add(filter(c, e.getValue(), null));
    }
    return DSL.and(parts);
  }

  private Condition filter(GridColumn c, Filter f, String inheritedType) {
    if (f == null) {
      throw new BadGridRequestException("empty filter on " + c.colId());
    }
    String family = f.filterType() != null ? f.filterType() : inheritedType;
    if (f.conditions() != null) {
      return combined(c, f, family);
    }
    if (family == null) {
      throw new BadGridRequestException("filterType missing on " + c.colId());
    }
    return switch (family) {
      case "text" -> text(c, f);
      case "number" -> number(c, f);
      case "date" -> date(c, f);
      case "multi" -> multi(c, f);
      default -> throw new BadGridRequestException("unknown filterType: " + family);
    };
  }

  private Condition combined(GridColumn c, Filter f, String family) {
    if (f.conditions().isEmpty()) {
      return DSL.noCondition();
    }
    String op = f.operator() == null ? "AND" : f.operator().toUpperCase(Locale.ROOT);
    List<Condition> parts = new ArrayList<>();
    for (Filter sub : f.conditions()) {
      if (sub == null || sub.conditions() != null) {
        throw new BadGridRequestException("combined filters cannot nest on " + c.colId());
      }
      parts.add(filter(c, sub, family));
    }
    return switch (op) {
      case "AND" -> DSL.and(parts);
      case "OR" -> DSL.or(parts);
      default -> throw new BadGridRequestException("operator must be AND or OR: " + c.colId());
    };
  }

  private void requireFilterable(GridColumn c) {
    if (c.kind() == ColumnKind.JSON) {
      throw new BadGridRequestException("column cannot be filtered: " + c.colId());
    }
  }

  private Condition text(GridColumn c, Filter f) {
    if (!isText(c.kind())) {
      throw new BadGridRequestException("text filter on non-text column: " + c.colId());
    }
    String type = required(f.type(), "type", c);
    Field<String> value = DSL.coalesce(c.field().cast(String.class), "");
    if (type.equals("blank")) {
      return value.eq("");
    }
    if (type.equals("notBlank")) {
      return value.ne("");
    }
    String operand = textOperand(f.filter(), c);
    if (type.equals("regex")) {
      return regex(value, operand);
    }
    Field<String> lower = DSL.lower(value);
    String lo = operand.toLowerCase(Locale.ROOT);
    return switch (type) {
      case "equals" -> lower.eq(lo);
      case "notEqual" -> lower.ne(lo);
      case "contains" -> lower.like("%" + escapeLike(lo) + "%", LIKE_ESCAPE);
      case "notContains" -> lower.notLike("%" + escapeLike(lo) + "%", LIKE_ESCAPE);
      case "startsWith" -> lower.like(escapeLike(lo) + "%", LIKE_ESCAPE);
      case "endsWith" -> lower.like("%" + escapeLike(lo), LIKE_ESCAPE);
      default -> throw new BadGridRequestException("unknown text filter: " + type);
    };
  }

  private static String textOperand(Object raw, GridColumn c) {
    if (!(raw instanceof String s)) {
      throw new BadGridRequestException("text filter needs a string on " + c.colId());
    }
    return s;
  }

  private Condition regex(Field<String> value, String pattern) {
    if (pattern.length() > MAX_REGEX_LENGTH) {
      throw new BadGridRequestException("regex longer than " + MAX_REGEX_LENGTH + " characters");
    }
    try {
      Pattern.compile(pattern);
    } catch (PatternSyntaxException e) {
      throw new BadGridRequestException("invalid regex: " + e.getDescription());
    }
    return DSL.condition("REGEXP_LIKE({0}, {1})", value, DSL.val(pattern));
  }

  private Condition number(GridColumn c, Filter f) {
    if (!isNumeric(c.kind())) {
      throw new BadGridRequestException("number filter on non-numeric column: " + c.colId());
    }
    String type = required(f.type(), "type", c);
    Field<Object> field = c.field();
    return switch (type) {
      case "blank" -> field.isNull();
      case "notBlank" -> field.isNotNull();
      case "equals" -> field.eq(toValue(c, f.filter()));
      case "notEqual" -> field.isNotNull().and(field.ne(toValue(c, f.filter())));
      case "lessThan" -> field.lt(toValue(c, f.filter()));
      case "lessThanOrEqual" -> field.le(toValue(c, f.filter()));
      case "greaterThan" -> field.gt(toValue(c, f.filter()));
      case "greaterThanOrEqual" -> field.ge(toValue(c, f.filter()));
      case "inRange" -> {
        Object lo = toValue(c, f.filter());
        Object hi = toValue(c, f.filterTo());
        yield field.ge(lo).and(field.le(hi));
      }
      default -> throw new BadGridRequestException("unknown number filter: " + type);
    };
  }

  private Condition date(GridColumn c, Filter f) {
    if (c.kind() != ColumnKind.INSTANT) {
      throw new BadGridRequestException("date filter on non-date column: " + c.colId());
    }
    String type = required(f.type(), "type", c);
    Field<Object> field = c.field();
    if (type.equals("blank")) {
      return field.isNull();
    }
    if (type.equals("notBlank")) {
      return field.isNotNull();
    }
    if (type.equals("inRange")) {
      LocalDate from = day(f.dateFrom(), c);
      LocalDate to = day(f.dateTo(), c);
      return field.ge(startOf(from)).and(field.lt(startOf(to.plusDays(1))));
    }
    LocalDate d = day(f.dateFrom(), c);
    OffsetDateTime start = startOf(d);
    OffsetDateTime next = startOf(d.plusDays(1));
    return switch (type) {
      case "equals" -> field.ge(start).and(field.lt(next));
      case "notEqual" -> field.isNotNull().and(field.lt(start).or(field.ge(next)));
      case "lessThan" -> field.lt(start);
      case "greaterThan" -> field.ge(next);
      default -> throw new BadGridRequestException("unknown date filter: " + type);
    };
  }

  private Condition multi(GridColumn c, Filter f) {
    if (c.kind() == ColumnKind.INSTANT) {
      throw new BadGridRequestException("multi filter on date column: " + c.colId());
    }
    if (f.values() == null) {
      throw new BadGridRequestException("multi filter needs values on " + c.colId());
    }
    List<Object> members = new ArrayList<>();
    boolean withNull = false;
    for (Object v : f.values()) {
      if (v == null) {
        withNull = true;
      } else {
        members.add(toValue(c, v));
      }
    }
    Field<Object> field = c.field();
    if (c.kind() == ColumnKind.STRING_ARRAY) {
      List<Condition> any = new ArrayList<>();
      for (Object member : members) {
        any.add(DSL.condition("ARRAY_CONTAINS({0}, {1})", field, DSL.val((String) member)));
      }
      if (withNull) {
        any.add(DSL.condition("COALESCE(CARDINALITY({0}), 0) = 0", field));
      }
      return any.isEmpty() ? DSL.falseCondition() : DSL.or(any);
    }
    Condition in = members.isEmpty() ? DSL.falseCondition() : field.in(members);
    return withNull ? in.or(field.isNull()) : in;
  }

  // ------------------------------------------------------------------ values

  private static String required(String value, String what, GridColumn c) {
    if (value == null) {
      throw new BadGridRequestException("missing " + what + " on " + c.colId());
    }
    return value;
  }

  /** Converts a JSON scalar to the Java value bound for the column kind. */
  private static Object toValue(GridColumn c, Object raw) {
    if (raw == null) {
      throw new BadGridRequestException("missing value on " + c.colId());
    }
    ColumnKind kind = c.kind();
    if (isText(kind) || kind == ColumnKind.STRING_ARRAY) {
      if (raw instanceof String s) {
        return s;
      }
      throw new BadGridRequestException("expected a string on " + c.colId());
    }
    if (kind == ColumnKind.BOOL) {
      if (raw instanceof Boolean b) {
        return b;
      }
      if (raw instanceof String s && (s.equals("true") || s.equals("false"))) {
        return Boolean.valueOf(s);
      }
      throw new BadGridRequestException("expected a boolean on " + c.colId());
    }
    BigDecimal bd = decimal(raw, c);
    try {
      return switch (kind) {
        case INT -> bd.intValueExact();
        case LONG, DURATION -> bd.longValueExact();
        case DOUBLE -> bd.doubleValue();
        default -> throw new BadGridRequestException("not a number column: " + c.colId());
      };
    } catch (ArithmeticException e) {
      throw new BadGridRequestException("value out of range for " + c.colId());
    }
  }

  private static BigDecimal decimal(Object raw, GridColumn c) {
    try {
      if (raw instanceof BigDecimal bd) {
        return bd;
      }
      if (raw instanceof Number n) {
        return new BigDecimal(n.toString());
      }
      if (raw instanceof String s) {
        return new BigDecimal(s);
      }
    } catch (NumberFormatException e) {
      throw new BadGridRequestException("expected a number on " + c.colId());
    }
    throw new BadGridRequestException("expected a number on " + c.colId());
  }

  private static LocalDate day(String value, GridColumn c) {
    if (value == null) {
      throw new BadGridRequestException("missing date on " + c.colId());
    }
    try {
      return LocalDate.parse(value);
    } catch (DateTimeParseException e) {
      try {
        return OffsetDateTime.parse(value).atZoneSameInstant(ZoneOffset.UTC).toLocalDate();
      } catch (DateTimeParseException e2) {
        throw new BadGridRequestException("expected yyyy-MM-dd on " + c.colId());
      }
    }
  }

  private static OffsetDateTime startOf(LocalDate day) {
    return day.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime();
  }

  static boolean isText(ColumnKind kind) {
    return kind == ColumnKind.STRING || kind == ColumnKind.TEXT || kind == ColumnKind.ENUM;
  }

  static boolean isNumeric(ColumnKind kind) {
    return kind == ColumnKind.INT
        || kind == ColumnKind.LONG
        || kind == ColumnKind.DOUBLE
        || kind == ColumnKind.DURATION;
  }

  private static boolean needsNumeric(Aggregation agg) {
    return agg == Aggregation.SUM || agg == Aggregation.AVG || agg == Aggregation.P95;
  }

  // ------------------------------------------------------------------ helpers

  private Field<Object> sqlColumn(String sqlName) {
    return DSL.field(DSL.name(upper(tableName), columnName(sqlName)), Object.class);
  }

  /**
   * The stored name of a column. Columns are upper case unless the migration quotes them, as {@code
   * "end"} is quoted in {@code session}; IngestWriter writes the same spelling.
   */
  private static String columnName(String sqlName) {
    return QUOTED_LOWER_COLUMNS.contains(sqlName) ? sqlName : upper(sqlName);
  }

  @SuppressWarnings("unchecked")
  private static Field<Object> obj(Field<?> f) {
    return (Field<Object>) f;
  }

  @SuppressWarnings("unchecked")
  private static Field<? extends Number> number(Field<Object> f) {
    return (Field<? extends Number>) (Field<?>) f;
  }

  /** Escapes LIKE wildcards with {@link #LIKE_ESCAPE}. */
  static String escapeLike(String s) {
    StringBuilder sb = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      if (ch == '%' || ch == '_' || ch == LIKE_ESCAPE) {
        sb.append(LIKE_ESCAPE);
      }
      sb.append(ch);
    }
    return sb.toString();
  }

  private static String upper(String name) {
    return name.toUpperCase(Locale.ROOT);
  }
}
