package ccsa.store.grid;

import java.util.List;
import java.util.Map;

/**
 * The AG Grid Community infinite-row-model request, plus the ccsa {@code multi} filter and the
 * {@code groupBy} list.
 *
 * <p>Filter values are kept as untyped JSON scalars ({@code Object}); {@link GridQueryTranslator}
 * converts them according to the column kind and rejects values that do not fit.
 *
 * @param startRow first row, inclusive; null means 0
 * @param endRow last row, exclusive; null means {@code startRow + 100}
 * @param sortModel sort keys in priority order
 * @param filterModel filter per column id
 * @param groupBy ordered group-by column ids; empty or null means a plain row query
 */
public record GridRequest(
    Integer startRow,
    Integer endRow,
    List<SortItem> sortModel,
    Map<String, Filter> filterModel,
    List<String> groupBy) {

  /** An empty request: the first page of plain rows. */
  public static final GridRequest EMPTY = new GridRequest(null, null, null, null, null);

  /**
   * One sort key.
   *
   * @param colId the column id
   * @param sort {@code asc} or {@code desc}
   */
  public record SortItem(String colId, String sort) {}

  /**
   * A column filter, simple or combined.
   *
   * <p>Simple filters use {@code filterType} ({@code text}, {@code number}, {@code date} or {@code
   * multi}) and {@code type}. The text filter also accepts {@code type = regex} (ccsa extension).
   * Number filters use {@code filter} and {@code filterTo}; date filters use {@code dateFrom} and
   * {@code dateTo}, as AG Grid does; multi filters use {@code values}.
   *
   * <p>A combined filter sets {@code operator} ({@code AND} or {@code OR}, default AND) and {@code
   * conditions}, each of which is a simple filter that may omit {@code filterType}.
   *
   * @param filterType the filter family, or null when inherited from the combined parent
   * @param type the operator within the family, such as {@code contains} or {@code inRange}
   * @param filter the operand (text, number or date string)
   * @param filterTo the upper operand of a number range
   * @param dateFrom the first day of a date operand, {@code yyyy-MM-dd}
   * @param dateTo the last day of a date range, {@code yyyy-MM-dd}
   * @param values the members of a multi filter
   * @param operator {@code AND} or {@code OR} for a combined filter
   * @param conditions the parts of a combined filter; null for a simple filter
   */
  public record Filter(
      String filterType,
      String type,
      Object filter,
      Object filterTo,
      String dateFrom,
      String dateTo,
      List<Object> values,
      String operator,
      List<Filter> conditions) {

    /** A simple filter with at most one operand. */
    public static Filter simple(String filterType, String type, Object operand) {
      return new Filter(filterType, type, operand, null, null, null, null, null, null);
    }

    /** Filters joined by {@code AND} or {@code OR}. */
    public static Filter combined(String operator, List<Filter> conditions) {
      return new Filter(null, null, null, null, null, null, null, operator, conditions);
    }
  }
}
