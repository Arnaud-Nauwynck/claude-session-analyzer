package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The declared lengths of the string columns of one table, and of the elements of its string
 * arrays. A transcript can hold a path or a command longer than its column: such a value is cut,
 * since H2 would otherwise reject the whole session. H2 counts characters as Java does, in UTF-16
 * units.
 */
final class ColumnLimits {

  private final Map<String, Integer> limits;

  private ColumnLimits(Map<String, Integer> limits) {
    this.limits = limits;
  }

  static ColumnLimits of(Connection c, String table) throws SQLException {
    String sql =
        "SELECT c.COLUMN_NAME,"
            + " COALESCE(c.CHARACTER_MAXIMUM_LENGTH, e.CHARACTER_MAXIMUM_LENGTH)"
            + " FROM INFORMATION_SCHEMA.COLUMNS c"
            + " LEFT JOIN INFORMATION_SCHEMA.ELEMENT_TYPES e"
            + " ON e.OBJECT_SCHEMA = c.TABLE_SCHEMA AND e.OBJECT_NAME = c.TABLE_NAME"
            + " AND e.COLLECTION_TYPE_IDENTIFIER = c.DTD_IDENTIFIER"
            + " WHERE c.TABLE_SCHEMA = CURRENT_SCHEMA AND c.TABLE_NAME = ?";
    Map<String, Integer> limits = new HashMap<>();
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, table.toUpperCase(Locale.ROOT));
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          long max = rs.getLong(2);
          if (!rs.wasNull() && max < Integer.MAX_VALUE) {
            limits.put(rs.getString(1).toLowerCase(Locale.ROOT), (int) max);
          }
        }
      }
    }
    return new ColumnLimits(limits);
  }

  /** The value as it fits in the column. */
  Object fit(String column, Object value) {
    Integer max = limits.get(column);
    if (max == null) {
      return value;
    }
    if (value instanceof String s) {
      return cut(s, max);
    }
    if (value instanceof List<?> l) {
      return l.stream().map(v -> v instanceof String s ? cut(s, max) : v).toList();
    }
    return value;
  }

  /** At most {@code max} chars of the text, not splitting a surrogate pair. */
  static String cut(String s, int max) {
    if (s == null || s.length() <= max) {
      return s;
    }
    int end = Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max;
    return s.substring(0, end);
  }
}
