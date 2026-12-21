package ccsa.core.schema;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The column layout of a record type, derived once per class by reflection and cached. Columns
 * follow component order, which is what makes JSON and CSV output byte-stable.
 */
public final class RowSchema {

  private static final Map<Class<?>, RowSchema> CACHE = new ConcurrentHashMap<>();

  private final Class<? extends Record> type;
  private final List<ColumnDef> columns;
  private final Map<String, Method> accessors;

  private RowSchema(
      Class<? extends Record> type, List<ColumnDef> columns, Map<String, Method> accessors) {
    this.type = type;
    this.columns = List.copyOf(columns);
    this.accessors = Map.copyOf(accessors);
  }

  /** Returns the schema of {@code type}; the same instance on every call. */
  public static RowSchema of(Class<? extends Record> type) {
    return CACHE.computeIfAbsent(type, RowSchema::build);
  }

  public Class<? extends Record> type() {
    return type;
  }

  /** Columns in component order. */
  public List<ColumnDef> columns() {
    return columns;
  }

  /** The column with the given camelCase name, if any. */
  public Optional<ColumnDef> column(String name) {
    return columns.stream().filter(c -> c.name().equals(name)).findFirst();
  }

  /**
   * The value of {@code column} in {@code row}, which must be an instance of this schema's type.
   */
  Object valueOf(ColumnDef column, Record row) {
    try {
      return accessors.get(column.name()).invoke(row);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("cannot read " + column.name() + " of " + type, e);
    }
  }

  private static RowSchema build(Class<?> raw) {
    if (!raw.isRecord()) {
      throw new IllegalArgumentException(raw.getName() + " is not a record");
    }
    List<ColumnDef> columns = new ArrayList<>();
    Map<String, Method> accessors = new LinkedHashMap<>();
    for (RecordComponent rc : raw.getRecordComponents()) {
      Column col = rc.getAnnotation(Column.class);
      String name = col != null && !col.name().isEmpty() ? col.name() : rc.getName();
      ColumnKind kind = kindOf(rc, col);
      FilterType filter =
          col != null && col.filter() != FilterType.AUTO ? col.filter() : defaultFilter(kind);
      List<String> enums =
          kind == ColumnKind.ENUM
              ? Arrays.stream(rc.getType().getEnumConstants())
                  .map(e -> ((Enum<?>) e).name())
                  .toList()
              : List.of();
      List<Aggregation> aggs = col == null ? List.of() : Arrays.asList(col.aggs());
      columns.add(
          new ColumnDef(
              name,
              snakeCase(name),
              rc.getGenericType().getTypeName(),
              kind,
              filter,
              enums,
              col != null && col.groupable(),
              aggs,
              kind != ColumnKind.JSON && kind != ColumnKind.STRING_ARRAY,
              col != null && col.hidden(),
              col == null ? "" : col.description(),
              rc.isAnnotationPresent(Id.class),
              rc.isAnnotationPresent(Ref.class)));
      Method accessor = rc.getAccessor();
      accessor.setAccessible(true);
      accessors.put(name, accessor);
    }
    return new RowSchema(raw.asSubclass(Record.class), columns, accessors);
  }

  private static ColumnKind kindOf(RecordComponent rc, Column col) {
    Class<?> t = rc.getType();
    if (t == String.class) {
      return col != null && col.text() ? ColumnKind.TEXT : ColumnKind.STRING;
    }
    if (t == int.class || t == Integer.class) {
      return ColumnKind.INT;
    }
    if (t == long.class || t == Long.class) {
      return ColumnKind.LONG;
    }
    if (t == double.class || t == Double.class) {
      return ColumnKind.DOUBLE;
    }
    if (t == boolean.class || t == Boolean.class) {
      return ColumnKind.BOOL;
    }
    if (t == Instant.class) {
      return ColumnKind.INSTANT;
    }
    if (t == Duration.class) {
      return ColumnKind.DURATION;
    }
    if (t.isEnum()) {
      return ColumnKind.ENUM;
    }
    if (t.isArray() && t.getComponentType() == String.class
        || Collection.class.isAssignableFrom(t)) {
      return ColumnKind.STRING_ARRAY;
    }
    return ColumnKind.JSON;
  }

  private static FilterType defaultFilter(ColumnKind kind) {
    return switch (kind) {
      case STRING, TEXT -> FilterType.TEXT;
      case INT, LONG, DOUBLE, DURATION -> FilterType.NUMBER;
      case INSTANT -> FilterType.DATE;
      case ENUM, BOOL -> FilterType.MULTI;
      case JSON, STRING_ARRAY -> FilterType.NONE;
    };
  }

  /** camelCase to snake_case: entryUuid -> entry_uuid. */
  static String snakeCase(String camel) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < camel.length(); i++) {
      char c = camel.charAt(i);
      if (Character.isUpperCase(c)) {
        if (i > 0) {
          sb.append('_');
        }
        sb.append(Character.toLowerCase(c));
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }
}
