package ccsa.core.pattern;

import ccsa.core.pattern.CompiledPattern.CallTest;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.re2j.Matcher;
import com.google.re2j.Pattern;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import com.jayway.jsonpath.spi.json.JacksonJsonNodeJsonProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Compiles {@link PatternDef}s into a {@link PatternSet}, reporting every problem at once.
 *
 * <p>Expressions. RULE: {@code Tool(specifier)}; the specifier is a glob, a prefix {@code text:*},
 * or {@code domain:host} for {@code url}. GLOB: a glob over the field. REGEX: RE2/J over the field,
 * or {@code $.path =~ /regex/} over the call. JSONPATH: {@code $.path OP literal} over the call, OP
 * one of {@code ==}, {@code !=}, {@code =~}; the path is a plain Jayway path, without filters
 * {@code ?()} or recursive descent {@code ..}, so its cost is bounded by its length.
 *
 * <p>Globs: {@code *} and {@code **} match any text (including {@code /}); {@code ?} matches one
 * character. Matching is on the whole value.
 */
public final class PatternCompiler {

  /** Name of the field a tool's default value comes from when a pattern names none. */
  static final String URL_FIELD = "url";

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Configuration JSON_CONF =
      Configuration.builder().jsonProvider(new JacksonJsonNodeJsonProvider()).build();

  private static final Pattern RULE = Pattern.compile("^\\s*([^()\\s]+)\\((.*)\\)\\s*$");

  private static final Pattern PATH_REGEX = Pattern.compile("^\\s*(\\$\\S*)\\s*=~\\s*/(.*)/\\s*$");

  private static final Pattern JSON_TEST =
      Pattern.compile("^\\s*(\\$\\S*)\\s*(==|!=|=~)\\s*(.+?)\\s*$");

  private PatternCompiler() {}

  /**
   * Compiles the enabled patterns.
   *
   * @throws PatternException with every error when any enabled pattern is invalid
   */
  public static PatternSet compile(List<PatternDef> defs, MatchMode mode) {
    List<PatternError> errors = new ArrayList<>();
    List<CompiledPattern> out = new ArrayList<>();
    List<PatternDef> enabled = new ArrayList<>();
    Set<String> names = new HashSet<>();
    for (PatternDef def : defs) {
      if (!def.enabled()) {
        continue;
      }
      if (def.name() == null || def.name().isBlank()) {
        errors.add(new PatternError(null, -1, "name is required"));
        continue;
      }
      if (!names.add(def.name())) {
        errors.add(new PatternError(def.name(), -1, "duplicate pattern name"));
        continue;
      }
      try {
        out.add(compileOne(def));
        enabled.add(def);
      } catch (Failure f) {
        errors.add(new PatternError(def.name(), f.position, f.getMessage()));
      }
    }
    if (!errors.isEmpty()) {
      throw new PatternException(errors);
    }
    out.sort(
        Comparator.comparingInt(CompiledPattern::priority)
            .reversed()
            .thenComparing(p -> p.id().name()));
    return new PatternSet(out, enabled, mode);
  }

  /** A problem with one pattern; the position is in its expression, or -1. */
  private static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final int position;

    Failure(int position, String message) {
      super(message);
      this.position = position;
    }
  }

  private static CompiledPattern compileOne(PatternDef def) {
    if (def.syntax() == null) {
      throw new Failure(-1, "syntax is required");
    }
    String expr = def.expression();
    if (expr == null || expr.isBlank()) {
      throw new Failure(-1, "expression is empty");
    }
    ResultFilter filter = def.resultFilter() == null ? ResultFilter.ANY : def.resultFilter();
    List<Pattern> toolGlobs;
    CallTest test;
    switch (def.syntax()) {
      case RULE -> {
        Matcher m = RULE.matcher(expr);
        if (!m.matches()) {
          throw new Failure(0, "rule must look like Tool(specifier)");
        }
        toolGlobs = toolGlobs(m.group(1).strip());
        test = ruleTest(m.group(2), m.start(2), def.field());
      }
      case GLOB -> {
        toolGlobs = toolGlobs(def.tool());
        Pattern g = compileOrFail(globToRegex(expr), 0);
        String field = def.field();
        test = call -> matchesField(g, call, field, true);
      }
      case REGEX -> {
        toolGlobs = toolGlobs(def.tool());
        test = regexTest(expr, def.field());
      }
      case JSONPATH -> {
        toolGlobs = toolGlobs(def.tool());
        test = jsonPathTest(expr);
      }
      default -> throw new Failure(-1, "unknown syntax " + def.syntax());
    }
    PatternId id = new PatternId(def.name(), def.group());
    return new CompiledPattern(id, def.priority(), toolGlobs, filter, test);
  }

  /** The test of a RULE specifier: a prefix, a domain, or a glob. */
  private static CallTest ruleTest(String spec, int offset, String field) {
    if (spec.isEmpty()) {
      throw new Failure(offset, "empty specifier");
    }
    if (spec.startsWith("domain:")) {
      String host = spec.substring("domain:".length());
      if (host.isEmpty()) {
        throw new Failure(offset, "empty domain");
      }
      Pattern re =
          compileOrFail("[A-Za-z][A-Za-z0-9+.-]*://" + escape(host) + "(?:[:/?#].*)?", offset);
      return call -> matchesField(re, call, URL_FIELD, true);
    }
    String regex;
    if (spec.endsWith(":*")) {
      regex = escape(spec.substring(0, spec.length() - 2)) + "(?:\\s.*)?";
    } else {
      regex = globToRegex(spec);
    }
    Pattern re = compileOrFail(regex, offset);
    return call -> matchesField(re, call, field, true);
  }

  /** REGEX: RE2/J searched in the field, or the form {@code $.path =~ /regex/}. */
  private static CallTest regexTest(String expr, String field) {
    Matcher path = PATH_REGEX.matcher(expr);
    if (path.matches()) {
      JsonPath compiled = compilePath(path.group(1), path.start(1));
      Pattern re = compileOrFail(path.group(2), path.start(2));
      return call -> {
        String v = read(call, compiled);
        return v != null && re.matcher(v).find();
      };
    }
    Pattern re = compileOrFail(expr, 0);
    return call -> matchesField(re, call, field, false);
  }

  /** JSONPATH: {@code $.path OP literal}. */
  private static CallTest jsonPathTest(String expr) {
    Matcher m = JSON_TEST.matcher(expr);
    if (!m.matches()) {
      throw new Failure(0, "expected $.path ==, != or =~ literal");
    }
    JsonPath path = compilePath(m.group(1), m.start(1));
    String op = m.group(2);
    String literal = m.group(3);
    int litAt = m.start(3);
    if (op.equals("=~")) {
      Pattern re = compileOrFail(unwrapRegex(literal), litAt);
      return call -> {
        String v = read(call, path);
        return v != null && re.matcher(v).find();
      };
    }
    String value = unquote(literal);
    boolean equal = op.equals("==");
    return call -> {
      String v = read(call, path);
      return v != null && v.equals(value) == equal;
    };
  }

  private static JsonPath compilePath(String path, int position) {
    if (path.contains("?(") || path.contains("..") || path.contains("[?")) {
      throw new Failure(position, "filters and recursive descent are not supported in JSONPath");
    }
    try {
      return JsonPath.compile(path);
    } catch (RuntimeException e) {
      throw new Failure(position, "invalid JSONPath: " + e.getMessage());
    }
  }

  /** The text a path selects in the call's document, or null when it selects nothing. */
  private static String read(ToolCall call, JsonPath path) {
    ObjectNode doc = document(call);
    Object found;
    try {
      found = path.read(doc, JSON_CONF);
    } catch (PathNotFoundException e) {
      return null;
    }
    return text(found);
  }

  /** The document a JSONPath sees: {@code {"tool": ..., "input": {...}}}. */
  static ObjectNode document(ToolCall call) {
    ObjectNode doc = NODES.objectNode();
    doc.put("tool", call.name() == null ? "" : call.name());
    doc.set("input", call.input() == null ? NODES.nullNode() : call.input());
    return doc;
  }

  private static String text(Object found) {
    if (found == null) {
      return null;
    }
    if (found instanceof JsonNode n) {
      if (n.isNull()) {
        return null;
      }
      return n.isValueNode() ? n.asText() : n.toString();
    }
    return found.toString();
  }

  /** The tool names a pattern applies to: alternatives split by {@code |}, each a glob. */
  private static List<Pattern> toolGlobs(String tool) {
    if (tool == null || tool.isBlank()) {
      throw new Failure(-1, "tool is required");
    }
    List<Pattern> out = new ArrayList<>();
    for (String alt : tool.split("\\|")) {
      String g = alt.strip();
      if (!g.isEmpty()) {
        out.add(compileOrFail(globToRegex(g), 0));
      }
    }
    if (out.isEmpty()) {
      throw new Failure(-1, "tool is required");
    }
    return out;
  }

  /** The default field of a tool, or the whole input as JSON when the tool is unknown. */
  static String defaultField(String tool) {
    if (tool == null) {
      return null;
    }
    return switch (tool) {
      case "Bash" -> "command";
      case "Edit", "MultiEdit", "Write", "Read" -> "file_path";
      case "NotebookEdit", "NotebookRead" -> "notebook_path";
      case "Grep", "Glob" -> "pattern";
      case "WebFetch" -> URL_FIELD;
      case "Agent", "Task" -> "subagent_type";
      default -> null;
    };
  }

  /**
   * The value a test reads: the named field, or the default of the tool; the whole input as JSON
   * when the tool has no default field. Null when the call has no input or the field is absent.
   */
  static String fieldValue(ToolCall call, String field) {
    JsonNode in = call.input();
    if (in == null) {
      return null;
    }
    String name = field != null ? field : defaultField(call.name());
    if (name == null) {
      return in.toString();
    }
    JsonNode v = in.get(name);
    if (v == null || v.isNull()) {
      return null;
    }
    return v.isValueNode() ? v.asText() : v.toString();
  }

  /** Whether a regex matches the field of a call; an absent field never matches. */
  private static boolean matchesField(Pattern re, ToolCall call, String field, boolean whole) {
    String v = fieldValue(call, field);
    if (v == null) {
      return false;
    }
    return whole ? re.matcher(v).matches() : re.matcher(v).find();
  }

  /** Translates a glob to RE2/J syntax for a full match: {@code *} any text, {@code ?} one char. */
  static String globToRegex(String glob) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < glob.length(); i++) {
      char c = glob.charAt(i);
      if (c == '*') {
        sb.append(".*");
        while (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
          i++;
        }
      } else if (c == '?') {
        sb.append('.');
      } else {
        sb.append(escapeChar(c));
      }
    }
    return sb.toString();
  }

  /** Escapes every character as a literal. */
  static String escape(String text) {
    StringBuilder sb = new StringBuilder();
    for (char c : text.toCharArray()) {
      sb.append(escapeChar(c));
    }
    return sb.toString();
  }

  private static String escapeChar(char c) {
    return "\\.+*?()[]{}^$|\\".indexOf(c) >= 0 ? "\\" + c : String.valueOf(c);
  }

  private static Pattern compileOrFail(String regex, int position) {
    try {
      return Pattern.compile(regex);
    } catch (RuntimeException e) {
      throw new Failure(position, "invalid regular expression: " + e.getMessage());
    }
  }

  /** The body of {@code /regex/}, or a quoted or bare literal taken as it is. */
  private static String unwrapRegex(String literal) {
    if (literal.length() >= 2 && literal.startsWith("/") && literal.endsWith("/")) {
      return literal.substring(1, literal.length() - 1);
    }
    return unquote(literal);
  }

  /** The inside of a single- or double-quoted literal; a bare literal as it is. */
  static String unquote(String literal) {
    if (literal.length() >= 2
        && (literal.startsWith("'") && literal.endsWith("'")
            || literal.startsWith("\"") && literal.endsWith("\""))) {
      return literal.substring(1, literal.length() - 1);
    }
    return literal;
  }
}
