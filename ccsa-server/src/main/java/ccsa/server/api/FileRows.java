package ccsa.server.api;

import ccsa.server.redact.RedactionService;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rows of the file queries as they leave the server: instants converted and text redacted. */
final class FileRows {

  /** Values that are sent back to the server as they are, so masking them would break it. */
  private static final Set<String> KEPT = Set.of("id", "key", "project", "kinds", "bucket");

  private FileRows() {}

  static List<Map<String, Object>> clean(
      List<Map<String, Object>> rows, RedactionService redaction) {
    List<Map<String, Object>> out = new ArrayList<>(rows.size());
    for (Map<String, Object> row : rows) {
      out.add(clean(row, redaction));
    }
    return out;
  }

  static Map<String, Object> clean(Map<String, Object> row, RedactionService redaction) {
    Map<String, Object> out = new LinkedHashMap<>();
    row.forEach(
        (key, v) -> {
          Object value = v;
          if (v instanceof OffsetDateTime t) {
            value = t.toInstant();
          } else if (v instanceof String s
              && !KEPT.contains(key)
              && !key.endsWith("Id")
              && !key.endsWith("Uuid")) {
            value = redaction.apply(s);
          }
          out.put(key, value);
        });
    return out;
  }
}
