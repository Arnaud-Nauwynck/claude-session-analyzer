package ccsa.core.drift;

import ccsa.core.model.Entry;
import ccsa.core.model.EntryHeader;
import ccsa.core.model.SourcePos;
import ccsa.core.model.UnknownEntry;
import ccsa.core.parse.ParseResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Unknown entry types, content block types and fields, per Claude Code {@code version}.
 *
 * <p>Reports are mergeable, so files can be parsed in parallel and combined. Rendering is sorted by
 * version and then by finding, so the same input always gives the same output. Example values are
 * shapes only (for example {@code string(12)}), never content.
 */
public final class DriftReport {

  /** Version label for entries that carry no {@code version} field. */
  public static final String NO_VERSION = "(none)";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** What kind of schema element was not recognised. */
  public enum Kind {
    ENTRY_TYPE("unknown-entry-type"),
    BLOCK_TYPE("unknown-block-type"),
    FIELD("unknown-field");

    private final String label;

    Kind(String label) {
      this.label = label;
    }

    /** Stable kebab-case label used in rendered output. */
    public String label() {
      return label;
    }
  }

  /**
   * One unrecognised element within a version.
   *
   * @param kind the kind of element
   * @param name the entry type, block type, or dotted field path such as {@code user.message.x}
   */
  public record Finding(Kind kind, String name) implements Comparable<Finding> {
    @Override
    public int compareTo(Finding o) {
      int c = kind.compareTo(o.kind);
      return c != 0 ? c : name.compareTo(o.name);
    }
  }

  /**
   * How often a finding occurred and where it first occurred.
   *
   * @param count number of occurrences (entries counted once each)
   * @param first the earliest occurrence by (file, line, offset)
   * @param example a shape of the value for fields, or null
   */
  public record Occurrence(long count, SourcePos first, String example) {
    Occurrence merge(Occurrence o) {
      boolean takeOther = comparePos(o.first, first) < 0;
      return new Occurrence(
          count + o.count, takeOther ? o.first : first, takeOther ? o.example : example);
    }
  }

  private final Map<String, Map<Finding, Occurrence>> byVersion = new TreeMap<>();
  private long files;
  private long entries;
  private long skippedLines;

  /** Records the unrecognised parts of one parsed entry. */
  public void recordEntry(Entry e) {
    EntryHeader h = e.header();
    String version = h.version() == null ? NO_VERSION : h.version();
    String type = h.type() == null ? "(missing)" : h.type();
    if (e instanceof UnknownEntry || !KnownSchema.ENTRY_TYPES.contains(type)) {
      add(version, new Finding(Kind.ENTRY_TYPE, type), e.pos(), null);
      return;
    }
    Iterator<Map.Entry<String, JsonNode>> fields = e.raw().fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> f = fields.next();
      if (!KnownSchema.entryFields(type).contains(f.getKey())) {
        add(
            version,
            new Finding(Kind.FIELD, type + "." + f.getKey()),
            e.pos(),
            shape(f.getValue()));
      }
    }
    JsonNode message = e.raw().get("message");
    if (message != null && message.isObject()) {
      Iterator<Map.Entry<String, JsonNode>> mf = message.fields();
      while (mf.hasNext()) {
        Map.Entry<String, JsonNode> f = mf.next();
        if (!KnownSchema.MESSAGE_FIELDS.contains(f.getKey())) {
          add(
              version,
              new Finding(Kind.FIELD, type + ".message." + f.getKey()),
              e.pos(),
              shape(f.getValue()));
        }
      }
      JsonNode content = message.get("content");
      if (content != null && content.isArray()) {
        for (JsonNode block : content) {
          String bt = blockType(block);
          if (!KnownSchema.BLOCK_TYPES.contains(bt)) {
            add(version, new Finding(Kind.BLOCK_TYPE, bt), e.pos(), null);
          }
        }
      }
    }
  }

  /** Counts one parsed file; call with the result of {@link ccsa.core.parse.SessionFileParser}. */
  public void recordFile(ParseResult result) {
    files++;
    entries += result.entries();
    skippedLines += result.skipped().size();
  }

  /** Returns a new report with the totals and findings of both. Neither input is changed. */
  public DriftReport merge(DriftReport other) {
    DriftReport r = new DriftReport();
    r.absorb(this);
    r.absorb(other);
    return r;
  }

  public long files() {
    return files;
  }

  public long entries() {
    return entries;
  }

  public long skippedLines() {
    return skippedLines;
  }

  /**
   * True when an unknown entry type, block type or field was found that is not acknowledged. Known
   * unknown entry types (see {@link #isAcknowledged}) are reported but do not count as drift.
   */
  public boolean hasDrift() {
    return byVersion.values().stream()
        .anyMatch(m -> m.keySet().stream().anyMatch(f -> !isAcknowledged(f)));
  }

  /**
   * True when the finding is listed as acknowledged in {@link KnownSchema}: an entry type in {@code
   * ACKNOWLEDGED_ENTRY_TYPES}, a field in {@code ACKNOWLEDGED_FIELDS} or a block type in {@code
   * ACKNOWLEDGED_BLOCK_TYPES}. Acknowledged findings are reported but do not count as drift.
   */
  public static boolean isAcknowledged(Finding f) {
    return switch (f.kind()) {
      case ENTRY_TYPE -> KnownSchema.ACKNOWLEDGED_ENTRY_TYPES.contains(f.name());
      case FIELD -> KnownSchema.ACKNOWLEDGED_FIELDS.contains(f.name());
      case BLOCK_TYPE -> KnownSchema.ACKNOWLEDGED_BLOCK_TYPES.contains(f.name());
    };
  }

  /** Findings by version, sorted; read-only view. */
  public Map<String, Map<Finding, Occurrence>> byVersion() {
    return Collections.unmodifiableMap(byVersion);
  }

  /**
   * Renders a human-readable report. File paths are shown relative to {@code base}, using {@code
   * /}.
   */
  public String renderText(Path base) {
    StringBuilder sb = new StringBuilder();
    sb.append("ccsa drift report\n");
    sb.append("files: ")
        .append(files)
        .append("  entries: ")
        .append(entries)
        .append("  skipped lines: ")
        .append(skippedLines)
        .append('\n');
    sb.append("drift: ").append(hasDrift() ? "found" : "none").append('\n');
    for (Map.Entry<String, Map<Finding, Occurrence>> v : byVersion.entrySet()) {
      sb.append("version ").append(v.getKey()).append('\n');
      for (Map.Entry<Finding, Occurrence> f : v.getValue().entrySet()) {
        Occurrence o = f.getValue();
        sb.append("  ")
            .append(f.getKey().kind().label())
            .append(' ')
            .append(f.getKey().name())
            .append("  count=")
            .append(o.count())
            .append("  first=")
            .append(rel(o.first().file(), base))
            .append(':')
            .append(o.first().lineNo());
        if (o.example() != null) {
          sb.append("  example=").append(o.example());
        }
        if (isAcknowledged(f.getKey())) {
          sb.append("  acknowledged");
        }
        sb.append('\n');
      }
    }
    return sb.toString();
  }

  /** Renders the same content as {@link #renderText(Path)}, as pretty-printed JSON. */
  public String renderJson(Path base) {
    ObjectNode root = MAPPER.createObjectNode();
    root.put("files", files);
    root.put("entries", entries);
    root.put("skippedLines", skippedLines);
    root.put("drift", hasDrift());
    ArrayNode versions = root.putArray("versions");
    for (Map.Entry<String, Map<Finding, Occurrence>> v : byVersion.entrySet()) {
      ObjectNode vn = versions.addObject();
      vn.put("version", v.getKey());
      ArrayNode findings = vn.putArray("findings");
      for (Map.Entry<Finding, Occurrence> f : v.getValue().entrySet()) {
        Occurrence o = f.getValue();
        ObjectNode fn = findings.addObject();
        fn.put("kind", f.getKey().kind().label());
        fn.put("name", f.getKey().name());
        fn.put("count", o.count());
        fn.put("file", rel(o.first().file(), base));
        fn.put("line", o.first().lineNo());
        if (o.example() != null) {
          fn.put("example", o.example());
        }
        fn.put("acknowledged", isAcknowledged(f.getKey()));
      }
    }
    try {
      return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private void absorb(DriftReport o) {
    files += o.files;
    entries += o.entries;
    skippedLines += o.skippedLines;
    for (Map.Entry<String, Map<Finding, Occurrence>> v : o.byVersion.entrySet()) {
      Map<Finding, Occurrence> target = byVersion.computeIfAbsent(v.getKey(), k -> new TreeMap<>());
      for (Map.Entry<Finding, Occurrence> f : v.getValue().entrySet()) {
        target.merge(f.getKey(), f.getValue(), Occurrence::merge);
      }
    }
  }

  private void add(String version, Finding finding, SourcePos pos, String example) {
    byVersion
        .computeIfAbsent(version, k -> new TreeMap<>())
        .merge(finding, new Occurrence(1, pos, example), Occurrence::merge);
  }

  private static String blockType(JsonNode block) {
    if (block.isObject() && block.hasNonNull("type")) {
      return block.get("type").asText();
    }
    return "(missing)";
  }

  /** A value's shape only, so no content is ever printed. */
  static String shape(JsonNode v) {
    if (v.isNull()) {
      return "null";
    }
    if (v.isTextual()) {
      return "string(" + v.textValue().length() + ")";
    }
    if (v.isNumber()) {
      return "number";
    }
    if (v.isBoolean()) {
      return "boolean";
    }
    if (v.isArray()) {
      return "array(" + v.size() + ")";
    }
    if (v.isObject()) {
      return "object";
    }
    return "other";
  }

  private static int comparePos(SourcePos a, SourcePos b) {
    int c = Objects.toString(a.file()).compareTo(Objects.toString(b.file()));
    if (c != 0) {
      return c;
    }
    c = Long.compare(a.lineNo(), b.lineNo());
    return c != 0 ? c : Long.compare(a.byteOffset(), b.byteOffset());
  }

  private static String rel(Path file, Path base) {
    if (file == null) {
      return "(unknown)";
    }
    try {
      return base.toAbsolutePath()
          .normalize()
          .relativize(file.toAbsolutePath().normalize())
          .toString()
          .replace('\\', '/');
    } catch (IllegalArgumentException e) {
      return file.toString();
    }
  }
}
