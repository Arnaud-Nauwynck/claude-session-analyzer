package ccsa.core.schema;

import java.util.List;

/**
 * One column of an extract row, as used for DB columns, JSON fields and grid column definitions.
 *
 * @param name camelCase JSON name
 * @param sqlName snake_case column name
 * @param javaType the generic Java type of the component
 * @param kind storage and serialization kind
 * @param filterType resolved filter widget (never AUTO)
 * @param enumValues constant names for ENUM columns, in declaration order; empty otherwise
 * @param groupable whether grouped views may group by this column
 * @param aggregations aggregations declared for this column
 * @param sortable false for JSON and STRING_ARRAY columns
 * @param hidden hidden by default in the grid
 * @param description human-readable description
 * @param id whether this is the session id column
 * @param ref whether this is a reference column
 */
public record ColumnDef(
    String name,
    String sqlName,
    String javaType,
    ColumnKind kind,
    FilterType filterType,
    List<String> enumValues,
    boolean groupable,
    List<Aggregation> aggregations,
    boolean sortable,
    boolean hidden,
    String description,
    boolean id,
    boolean ref) {

  public ColumnDef {
    enumValues = List.copyOf(enumValues);
    aggregations = List.copyOf(aggregations);
  }
}
