package ccsa.core.pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Reads and writes pattern files in YAML.
 *
 * <p>The file has {@code version}, optionally {@code matchMode} ({@code FIRST} or {@code ALL}),
 * {@code builtinPack} (default true), {@code patterns} and {@code fileRules} (the user file-access
 * rules of E18: a list, kept as written). Each pattern has {@code name},
 * {@code syntax} and {@code expression}, and optionally {@code group}, {@code tool} (default
 * {@code *}), {@code field}, {@code resultFilter} ({@code OK}, {@code ERROR} or {@code ANY}; default
 * {@code ANY}), {@code priority} (default 0), {@code enabled} (default true) and {@code version}
 * (default 1). Unknown keys are errors, so a misspelt key cannot be silently ignored.
 *
 * <p>Writing is deterministic: keys in a fixed order, patterns sorted by group then name, and
 * absent optional values left out. Reading and writing again gives the same bytes.
 */
public final class PatternFiles {

  private static final String FILE_VERSION = "version";
  private static final String MATCH_MODE = "matchMode";
  private static final String BUILTIN_PACK = "builtinPack";
  private static final String PATTERNS = "patterns";
  private static final String FILE_RULES = "fileRules";
  private static final Set<String> FILE_KEYS =
      Set.of(FILE_VERSION, MATCH_MODE, BUILTIN_PACK, PATTERNS, FILE_RULES);
  private static final Set<String> PATTERN_KEYS =
      Set.of(
          "name",
          "group",
          "tool",
          "syntax",
          "expression",
          "field",
          "resultFilter",
          "priority",
          "enabled",
          "version");

  private static final ObjectMapper YAML =
      new ObjectMapper(
          YAMLFactory.builder()
              .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
              .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
              .enable(YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR)
              .build());

  private PatternFiles() {}

  /**
   * Reads a pattern file.
   *
   * @throws PatternFileException with every problem found, when the file is not valid
   */
  public static PatternFile read(String yaml) {
    JsonNode root;
    try {
      root = YAML.readTree(yaml);
    } catch (JsonProcessingException e) {
      throw new PatternFileException(List.of("not valid YAML: " + firstLine(e)));
    }
    List<String> errors = new ArrayList<>();
    if (root == null || !root.isObject()) {
      throw new PatternFileException(List.of("the file must be a YAML mapping"));
    }
    unknownKeys(root, FILE_KEYS, "", errors);

    int version = PatternFile.CURRENT_VERSION;
    JsonNode v = root.get(FILE_VERSION);
    if (v == null) {
      errors.add("version: required");
    } else if (!v.isInt() || v.asInt() != PatternFile.CURRENT_VERSION) {
      errors.add("version: must be " + PatternFile.CURRENT_VERSION + ", got " + v);
    }

    MatchMode mode = MatchMode.FIRST;
    JsonNode m = root.get(MATCH_MODE);
    if (m != null) {
      mode = enumValue(m, MatchMode.class, MATCH_MODE, errors);
    }

    boolean builtin = true;
    JsonNode b = root.get(BUILTIN_PACK);
    if (b != null) {
      if (b.isBoolean()) {
        builtin = b.asBoolean();
      } else {
        errors.add(BUILTIN_PACK + ": must be true or false, got " + b);
      }
    }

    List<PatternDef> patterns = new ArrayList<>();
    JsonNode ps = root.get(PATTERNS);
    if (ps != null) {
      if (!ps.isArray()) {
        errors.add(PATTERNS + ": must be a list");
      } else {
        for (int i = 0; i < ps.size(); i++) {
          PatternDef d = pattern(ps.get(i), PATTERNS + "[" + i + "]", errors);
          if (d != null) {
            patterns.add(d);
          }
        }
      }
    }
    List<JsonNode> fileRules = new ArrayList<>();
    JsonNode fr = root.get(FILE_RULES);
    if (fr != null && !fr.isNull()) {
      if (!fr.isArray()) {
        errors.add(FILE_RULES + ": must be a list");
      } else {
        fr.forEach(fileRules::add);
      }
    }
    if (!errors.isEmpty()) {
      throw new PatternFileException(errors);
    }
    return new PatternFile(version, mode, builtin, List.copyOf(patterns), fileRules);
  }

  private static PatternDef pattern(JsonNode n, String where, List<String> errors) {
    if (!n.isObject()) {
      errors.add(where + ": must be a mapping");
      return null;
    }
    int before = errors.size();
    unknownKeys(n, PATTERN_KEYS, where + ": ", errors);
    String name = text(n, "name", where, errors, true);
    if (name != null && name.isBlank()) {
      errors.add(where + ": name must not be blank");
    }
    String at = name == null || name.isBlank() ? where : where + " (" + name + ")";
    String group = text(n, "group", at, errors, false);
    String tool = text(n, "tool", at, errors, false);
    String expression = text(n, "expression", at, errors, true);
    String field = text(n, "field", at, errors, false);
    Syntax syntax = required(n, "syntax", Syntax.class, at, errors);
    ResultFilter filter = optional(n, "resultFilter", ResultFilter.class, at, errors);
    int priority = integer(n, "priority", 0, at, errors);
    boolean enabled = bool(n, "enabled", true, at, errors);
    int version = integer(n, "version", 1, at, errors);
    if (errors.size() > before) {
      return null;
    }
    return new PatternDef(
        name,
        group,
        tool == null ? "*" : tool,
        syntax,
        expression,
        field,
        filter == null ? ResultFilter.ANY : filter,
        priority,
        enabled,
        version);
  }

  /** The text of a key; null when absent. */
  private static String text(
      JsonNode n, String key, String at, List<String> errors, boolean required) {
    JsonNode v = n.get(key);
    if (v == null || v.isNull()) {
      if (required) {
        errors.add(at + ": " + key + " is required");
      }
      return null;
    }
    if (!v.isTextual()) {
      errors.add(at + ": " + key + " must be text, got " + v);
      return null;
    }
    return v.asText();
  }

  private static <E extends Enum<E>> E required(
      JsonNode n, String key, Class<E> type, String at, List<String> errors) {
    JsonNode v = n.get(key);
    if (v == null || v.isNull()) {
      errors.add(at + ": " + key + " is required");
      return null;
    }
    return enumValue(v, type, at + ": " + key, errors);
  }

  private static <E extends Enum<E>> E optional(
      JsonNode n, String key, Class<E> type, String at, List<String> errors) {
    JsonNode v = n.get(key);
    if (v == null || v.isNull()) {
      return null;
    }
    return enumValue(v, type, at + ": " + key, errors);
  }

  private static int integer(JsonNode n, String key, int def, String at, List<String> errors) {
    JsonNode v = n.get(key);
    if (v == null || v.isNull()) {
      return def;
    }
    if (!v.isIntegralNumber() || !v.canConvertToInt()) {
      errors.add(at + ": " + key + " must be an integer, got " + v);
      return def;
    }
    return v.asInt();
  }

  private static boolean bool(JsonNode n, String key, boolean def, String at, List<String> errors) {
    JsonNode v = n.get(key);
    if (v == null || v.isNull()) {
      return def;
    }
    if (!v.isBoolean()) {
      errors.add(at + ": " + key + " must be true or false, got " + v);
      return def;
    }
    return v.asBoolean();
  }

  /** The enum constant named by a value, or null with an error when it names none. */
  private static <E extends Enum<E>> E enumValue(
      JsonNode v, Class<E> type, String where, List<String> errors) {
    if (v.isTextual()) {
      for (E c : type.getEnumConstants()) {
        if (c.name().equals(v.asText())) {
          return c;
        }
      }
    }
    errors.add(
        where
            + ": unknown value "
            + v
            + " (expected "
            + String.join(", ", names(type))
            + ")");
    return null;
  }

  private static <E extends Enum<E>> List<String> names(Class<E> type) {
    List<String> out = new ArrayList<>();
    for (E c : type.getEnumConstants()) {
      out.add(c.name());
    }
    return out;
  }

  /** Reports each key of an object that the allowed set does not name. */
  private static void unknownKeys(JsonNode n, Set<String> allowed, String prefix, List<String> e) {
    Iterator<String> it = n.fieldNames();
    while (it.hasNext()) {
      String key = it.next();
      if (!allowed.contains(key)) {
        e.add(prefix + "unknown key " + key);
      }
    }
  }

  private static String firstLine(JsonProcessingException e) {
    String m = e.getOriginalMessage();
    int nl = m == null ? -1 : m.indexOf('\n');
    return nl < 0 ? String.valueOf(m) : m.substring(0, nl);
  }

  /** Writes a pattern file, deterministically. */
  public static String write(PatternFile file) {
    ObjectNode root = YAML.createObjectNode();
    root.put(FILE_VERSION, file.version());
    root.put(MATCH_MODE, file.matchMode().name());
    root.put(BUILTIN_PACK, file.builtinPack());
    ArrayNode arr = root.putArray(PATTERNS);
    List<PatternDef> sorted = new ArrayList<>(file.patterns());
    sorted.sort(
        Comparator.comparing(PatternDef::group, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(PatternDef::name));
    for (PatternDef d : sorted) {
      ObjectNode p = arr.addObject();
      p.put("name", d.name());
      if (d.group() != null) {
        p.put("group", d.group());
      }
      p.put("tool", d.tool());
      p.put("syntax", d.syntax().name());
      p.put("expression", d.expression());
      if (d.field() != null) {
        p.put("field", d.field());
      }
      p.put("resultFilter", d.resultFilter().name());
      p.put("priority", d.priority());
      p.put("enabled", d.enabled());
      p.put("version", d.version());
    }
    if (!file.fileRules().isEmpty()) {
      ArrayNode rules = root.putArray(FILE_RULES);
      file.fileRules().forEach(rules::add);
    }
    try {
      return YAML.writeValueAsString(root);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot write pattern file", e);
    }
  }
}
