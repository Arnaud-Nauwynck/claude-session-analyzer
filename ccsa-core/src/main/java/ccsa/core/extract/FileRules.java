package ccsa.core.extract;

import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.extract.FileRule.From;
import ccsa.core.extract.FileRule.Parser;
import ccsa.core.extract.FileRule.PathFilter;
import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternException;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.Syntax;
import com.fasterxml.jackson.databind.JsonNode;
import com.jayway.jsonpath.InvalidPathException;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the user file-access rules of a pattern file (the {@code fileRules} list, E18) and applies
 * them to tool calls.
 *
 * <p>Each rule is a mapping with: {@code pattern} (required; an expression in {@code syntax},
 * default {@code RULE}), {@code kind} (required: {@code scanned}, {@code read}, {@code written} or
 * {@code deleted}), {@code from} (required: {@code input}, {@code command-args} or {@code output}),
 * {@code field} (a JSONPath, required for {@code input} and not allowed otherwise), {@code parser}
 * ({@code lines}, {@code grep-prefix} or {@code regex}; for {@code output} only, default {@code
 * lines}), {@code regex} (required for {@code regex} and not allowed otherwise; must have a {@code
 * path} group) and {@code filter} (a list of globs; a leading {@code !} drops the matching paths).
 * Unknown keys are errors.
 *
 * <p>A {@code command-args} rule with a {@code Bash(spec)} pattern reads only the stages whose
 * command matches {@code spec} (see {@link FileRule#commandMatches}); the other stages of the same
 * command line are ignored, so {@code mytool cfg/a.yaml && echo done} gives {@code cfg/a.yaml} but
 * not {@code done}. Flag values are not recognised: a word after a flag such as {@code -o NAME} is
 * read as a positional argument, so {@code -o NAME} gives {@code NAME} as a path. Write a rule
 * whose specifier avoids such commands, or drop the path with a {@code filter}.
 */
public final class FileRules {

  /** The start of a {@code (?<name>} group, but not of a lookbehind. */
  private static final Pattern NAMED_GROUP = Pattern.compile("\\(\\?<(?![=!])");

  private static final Set<String> RULE_KEYS =
      Set.of("pattern", "syntax", "kind", "from", "field", "parser", "regex", "filter");

  private FileRules() {}

  /**
   * Parses the rules of a pattern file.
   *
   * @throws PatternFileException with every problem found, when a rule is not valid
   */
  public static List<FileRule> parse(List<JsonNode> nodes) {
    List<FileRule> rules = new ArrayList<>();
    List<String> errors = new ArrayList<>();
    // Every rule is checked, so the user sees all the problems at once.
    for (int i = 0; i < nodes.size(); i++) {
      try {
        rules.add(parseOne(nodes.get(i), "fileRules[" + i + "]"));
      } catch (RuleError e) {
        errors.addAll(e.problems());
      }
    }
    if (!errors.isEmpty()) {
      throw new PatternFileException(errors);
    }
    return List.copyOf(rules);
  }

  /** The strings a JSONPath selects in the tool input: a string, or the strings of an array. */
  static List<String> jsonPathValues(JsonNode input, String jsonPath) {
    List<String> out = new ArrayList<>();
    if (input == null) {
      return out;
    }
    Object found;
    try {
      found = JsonPath.read(input.toString(), jsonPath);
    } catch (PathNotFoundException e) {
      return out;
    }
    if (found instanceof String s) {
      out.add(s);
    } else if (found instanceof List<?> list) {
      for (Object o : list) {
        if (o instanceof String s) {
          out.add(s);
        }
      }
    }
    return out;
  }

  /** The paths a rule reads from the output text, with its parser. */
  static List<String> outputPaths(String text, Parser parser, com.google.re2j.Pattern regex) {
    List<String> out = new ArrayList<>();
    for (String line : text.split("\n")) {
      switch (parser) {
        case LINES -> {
          String v = line.strip();
          if (!v.isEmpty()) {
            out.add(v);
          }
        }
        case GREP_PREFIX -> {
          String v = line.strip();
          var m = FileEventExtractor.GREP_PREFIX.matcher(v);
          String path = m.find() ? m.group(1) : v;
          if (!path.isEmpty()) {
            out.add(path);
          }
        }
        case REGEX -> {
          var m = regex.matcher(line);
          while (m.find()) {
            String path = m.group("path");
            if (path != null && !path.isEmpty()) {
              out.add(path);
            }
          }
        }
      }
    }
    return out;
  }

  private static FileRule parseOne(JsonNode node, String at) {
    if (node == null || !node.isObject()) {
      throw new RuleError(List.of(at + ": must be a mapping"));
    }
    List<String> problems = new ArrayList<>();
    node.fieldNames()
        .forEachRemaining(
            k -> {
              if (!RULE_KEYS.contains(k)) {
                problems.add(at + ": unknown key " + k);
              }
            });

    String pattern = text(node, "pattern", at, problems);
    Syntax syntax = Syntax.RULE;
    if (node.has("syntax")) {
      String s = text(node, "syntax", at, problems);
      syntax = enumValue(Syntax.class, s, "syntax", at, problems);
    }
    Kind kind = null;
    String kindText = text(node, "kind", at, problems);
    if (kindText != null) {
      kind = enumValue(Kind.class, kindText, "kind", at, problems);
    }
    From from = null;
    String fromText = text(node, "from", at, problems);
    if (fromText != null) {
      from =
          switch (fromText) {
            case "input" -> From.INPUT;
            case "command-args" -> From.COMMAND_ARGS;
            case "output" -> From.OUTPUT;
            default -> {
              problems.add(at + ": from must be input, command-args or output, not " + fromText);
              yield null;
            }
          };
    }

    String field = node.has("field") ? text(node, "field", at, problems) : null;
    if (from == From.INPUT) {
      if (field == null) {
        problems.add(at + ": from input needs a field (a JSONPath)");
      } else {
        try {
          JsonPath.compile(field);
        } catch (InvalidPathException e) {
          problems.add(at + ": field is not a valid JSONPath: " + field);
        }
      }
    } else if (node.has("field")) {
      problems.add(at + ": field is only for from input");
    }

    Parser parser = null;
    if (from == From.OUTPUT) {
      parser = Parser.LINES;
      if (node.has("parser")) {
        String p = text(node, "parser", at, problems);
        parser =
            switch (p == null ? "" : p) {
              case "lines" -> Parser.LINES;
              case "grep-prefix" -> Parser.GREP_PREFIX;
              case "regex" -> Parser.REGEX;
              default -> {
                if (p != null) {
                  problems.add(at + ": parser must be lines, grep-prefix or regex, not " + p);
                }
                yield null;
              }
            };
      }
    } else if (node.has("parser")) {
      problems.add(at + ": parser is only for from output");
    }

    com.google.re2j.Pattern regex = null;
    boolean regexParser = parser == Parser.REGEX;
    if (regexParser) {
      String r = node.has("regex") ? text(node, "regex", at, problems) : null;
      if (r == null) {
        problems.add(at + ": parser regex needs a regex with a path group");
      } else {
        // RE2/J, which cannot backtrack; it only knows the (?P<name>...) form of named groups.
        String re2 = NAMED_GROUP.matcher(r).replaceAll("(?P<");
        try {
          regex = com.google.re2j.Pattern.compile(re2);
          if (!re2.contains("(?P<path>")) {
            problems.add(at + ": regex has no path group, (?<path>...)");
          }
        } catch (com.google.re2j.PatternSyntaxException e) {
          problems.add(at + ": regex is not valid (RE2 syntax): " + e.getDescription());
        }
      }
    } else if (node.has("regex")) {
      problems.add(at + ": regex is only for parser regex");
    }

    List<PathFilter> filters = new ArrayList<>();
    if (node.has("filter")) {
      JsonNode list = node.get("filter");
      if (!list.isArray()) {
        problems.add(at + ": filter must be a list of globs");
      } else {
        for (JsonNode g : list) {
          if (!g.isTextual()) {
            problems.add(at + ": a filter glob must be text");
            continue;
          }
          String glob = g.asText();
          boolean keep = !glob.startsWith("!");
          filters.add(new PathFilter(keep, FileRule.globRegex(keep ? glob : glob.substring(1))));
        }
      }
    }

    PatternSet matcher = null;
    if (pattern != null) {
      try {
        matcher =
            PatternCompiler.compile(List.of(PatternDef.of(at, syntax, pattern)), MatchMode.ALL);
      } catch (PatternException e) {
        e.errors().forEach(err -> problems.add(at + ": pattern " + err.message()));
      }
    }

    if (!problems.isEmpty()) {
      throw new RuleError(problems);
    }
    String commandSpec =
        from == From.COMMAND_ARGS && syntax == Syntax.RULE ? FileRule.specifierOf(pattern) : null;
    return new FileRule(
        pattern,
        matcher,
        kind,
        from,
        from == From.INPUT ? field : null,
        parser,
        regex,
        filters,
        commandSpec);
  }

  private static String text(JsonNode node, String key, String at, List<String> problems) {
    JsonNode v = node.get(key);
    if (v == null) {
      problems.add(at + ": " + key + " is required");
      return null;
    }
    if (!v.isTextual()) {
      problems.add(at + ": " + key + " must be text");
      return null;
    }
    return v.asText();
  }

  private static <E extends Enum<E>> E enumValue(
      Class<E> type, String value, String key, String at, List<String> problems) {
    if (value == null) {
      return null;
    }
    try {
      return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      problems.add(at + ": " + key + " " + value + " is not one of the allowed values");
      return null;
    }
  }

  /** A rule that failed, with every problem found in it. */
  private static final class RuleError extends RuntimeException {
    private final List<String> problems;

    RuleError(List<String> problems) {
      super(String.join("; ", problems), null, false, false);
      this.problems = List.copyOf(problems);
    }

    List<String> problems() {
      return problems;
    }
  }
}
