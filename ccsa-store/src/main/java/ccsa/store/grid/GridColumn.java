package ccsa.store.grid;

import ccsa.core.schema.Aggregation;
import ccsa.core.schema.ColumnKind;
import java.util.List;
import org.jooq.Field;

/**
 * A column the grid translator may read, filter, sort or group by.
 *
 * @param colId the column id the client sends (camelCase, as in the row record)
 * @param field the jOOQ field; only this is rendered into SQL
 * @param kind the value kind, which decides the allowed filters and aggregations
 * @param sortable whether the column may be sorted by
 * @param groupable whether the column may be a group-by key
 * @param aggregations aggregations offered for grouped views
 */
public record GridColumn(
    String colId,
    Field<Object> field,
    ColumnKind kind,
    boolean sortable,
    boolean groupable,
    List<Aggregation> aggregations) {

  public GridColumn {
    aggregations = List.copyOf(aggregations);
  }
}
