package ccsa.core.schema;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/**
 * RFC 4180 CSV for extract rows, with the same values as {@link RowJson}. Columns follow the schema
 * order. Fields are quoted when they contain a comma, quote or line break; list values are joined
 * with {@code ;}. Lines end in {@code \n}.
 */
public final class RowCsv {

  private RowCsv() {}

  /** Header line with the snake_case column names. */
  public static String header(RowSchema schema) {
    return schema.columns().stream()
        .map(c -> quote(c.sqlName()))
        .collect(Collectors.joining(",", "", "\n"));
  }

  /** One data line for {@code row}. */
  public static String line(RowSchema schema, Record row) {
    List<String> cells = new ArrayList<>();
    for (ColumnDef c : schema.columns()) {
      cells.add(quote(cell(c, schema.valueOf(c, row))));
    }
    return String.join(",", cells) + "\n";
  }

  /** Header plus one line per row. */
  public static String render(RowSchema schema, Collection<? extends Record> rows) {
    StringBuilder sb = new StringBuilder(header(schema));
    for (Record r : rows) {
      sb.append(line(schema, r));
    }
    return sb.toString();
  }

  private static String cell(ColumnDef c, Object v) {
    JsonNode n = RowJson.valueNode(c, v);
    if (n.isNull()) {
      return "";
    }
    if (n.isArray()) {
      List<String> parts = new ArrayList<>();
      n.forEach(e -> parts.add(e.asText()));
      return String.join(";", parts);
    }
    if (n.isObject()) {
      return n.toString();
    }
    return n.asText();
  }

  static String quote(String s) {
    if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
      return s;
    }
    return "\"" + s.replace("\"", "\"\"") + "\"";
  }
}
