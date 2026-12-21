package ccsa.core.schema;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;

/**
 * Deterministic JSON for extract rows. Fields follow component order, instants are ISO-8601 in UTC,
 * durations are whole milliseconds, and non-finite doubles become null (JSON has no NaN).
 */
public final class RowJson {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private RowJson() {}

  /** The row as an object node, fields in component order. */
  public static ObjectNode toNode(Record row) {
    RowSchema schema = RowSchema.of(row.getClass());
    ObjectNode out = F.objectNode();
    for (ColumnDef c : schema.columns()) {
      out.set(c.name(), valueNode(c, schema.valueOf(c, row)));
    }
    return out;
  }

  /** The row as one line of compact JSON. */
  public static String toJson(Record row) {
    try {
      return MAPPER.writeValueAsString(toNode(row));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  static JsonNode valueNode(ColumnDef c, Object v) {
    if (v == null) {
      return NullNode.getInstance();
    }
    return switch (c.kind()) {
      case STRING, TEXT -> F.textNode((String) v);
      case ENUM -> F.textNode(((Enum<?>) v).name());
      case INT -> F.numberNode((Integer) v);
      case LONG -> F.numberNode((Long) v);
      case DOUBLE -> {
        double d = (Double) v;
        yield Double.isFinite(d) ? F.numberNode(d) : NullNode.getInstance();
      }
      case BOOL -> F.booleanNode((Boolean) v);
      case INSTANT -> F.textNode(((Instant) v).toString());
      case DURATION -> F.numberNode(((Duration) v).toMillis());
      case STRING_ARRAY -> {
        ArrayNode a = F.arrayNode();
        for (Object o : v instanceof Collection<?> col ? col : Arrays.asList((Object[]) v)) {
          a.add(String.valueOf(o));
        }
        yield a;
      }
      case JSON -> v instanceof JsonNode j ? j : MAPPER.valueToTree(v);
    };
  }
}
