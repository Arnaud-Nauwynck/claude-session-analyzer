package ccsa.core.extract;

import ccsa.core.context.NormalizedPath;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternSet;
import ccsa.core.session.ToolCall;
import ccsa.core.shell.ParsedCommand.Token;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A user-defined file-access rule (E18): when a tool call matches {@code matcher}, the paths it
 * names become file events of {@code kind}, read from the call's input, its Bash command arguments
 * or its output.
 *
 * @param pattern the pattern as written, for messages
 * @param matcher the compiled pattern; the rule applies to a call it matches
 * @param kind what happened to the files
 * @param from where the paths come from
 * @param jsonPath for {@link From#INPUT}: the JSONPath to a string or an array of strings; else
 *     null
 * @param parser for {@link From#OUTPUT}: how the output is read; else null
 * @param regex for {@link Parser#REGEX}: a pattern with a {@code path} group; else null
 * @param filters path globs that keep or drop a path; empty to keep every path
 * @param commandSpec for {@link From#COMMAND_ARGS} with a rule pattern {@code Bash(spec)}: the
 *     specifier, such as {@code mytool*} or {@code git commit:*}; only the stages whose command
 *     matches it give paths. Null for any other pattern: every stage gives paths.
 */
public record FileRule(
    String pattern,
    PatternSet matcher,
    Kind kind,
    From from,
    String jsonPath,
    Parser parser,
    com.google.re2j.Pattern regex,
    List<PathFilter> filters,
    String commandSpec) {

  /** The specifier of a rule pattern {@code Tool(spec)}, or null when the pattern has none. */
  static String specifierOf(String pattern) {
    if (pattern == null) {
      return null;
    }
    Matcher m = RULE_SPECIFIER.matcher(pattern);
    return m.matches() ? m.group(1).strip() : null;
  }

  private static final Pattern RULE_SPECIFIER = Pattern.compile("^\\s*[^()]+\\((.*)\\)\\s*$");

  /**
   * True when a Bash stage's command matches the specifier, word by word: the program name matches
   * the first word, and each further word matches the argument at the same place. Extra arguments
   * after the specifier are allowed, so {@code mytool*} matches {@code mytool a b}. Always true
   * when the rule has no specifier.
   */
  public boolean commandMatches(List<Token> command) {
    if (commandSpec == null) {
      return true;
    }
    String[] words = specifierWords();
    if (command.isEmpty() || words.length > command.size()) {
      return false;
    }
    for (int i = 0; i < words.length; i++) {
      String actual = i == 0 ? BashExtractor.program(command.get(0).text()) : command.get(i).text();
      if (!globRegex(words[i]).matcher(actual).matches()) {
        return false;
      }
    }
    return true;
  }

  /**
   * Index of the first positional argument of a matching command: 1 after the program, or after the
   * words of the specifier, so that {@code git commit:*} does not read {@code commit} as a path.
   */
  public int commandArgsStart() {
    return commandSpec == null ? 1 : Math.max(1, specifierWords().length);
  }

  private String[] specifierWords() {
    String spec = commandSpec;
    if (spec.endsWith(":*")) {
      spec = spec.substring(0, spec.length() - 2);
    }
    return spec.strip().split("\\s+");
  }

  /** Where a rule reads its paths from. */
  public enum From {
    /** A JSONPath into the tool input. */
    INPUT,
    /** The positional arguments of the Bash command stages. */
    COMMAND_ARGS,
    /** The tool result text. */
    OUTPUT
  }

  /** How output text is split into paths. */
  public enum Parser {
    /** One path per line. */
    LINES,
    /** {@code path:line:} prefixes, as grep prints them; a line without one is taken whole. */
    GREP_PREFIX,
    /** The {@code path} group of a regular expression, for every match in a line. */
    REGEX
  }

  /**
   * A path glob that keeps ({@code keep}) or drops the paths it matches. The glob is tested against
   * the absolute path and the repo-relative path.
   */
  public record PathFilter(boolean keep, Pattern glob) {

    boolean matches(NormalizedPath p) {
      return glob.matcher(p.absolute()).matches()
          || (p.repoRelative() != null && glob.matcher(p.repoRelative()).matches());
    }
  }

  public FileRule {
    filters = List.copyOf(filters);
  }

  /** True when the rule applies to the tool call: its pattern matches the call. */
  public boolean matches(ToolCall call) {
    for (PatternId id : matcher.match(call)) {
      if (!id.equals(PatternId.UNCLASSIFIED)) {
        return true;
      }
    }
    return false;
  }

  /**
   * True when a path passes the filters: it matches no drop glob and, when there are keep globs, at
   * least one of them.
   */
  public boolean keeps(NormalizedPath p) {
    boolean hasKeep = false;
    boolean kept = false;
    for (PathFilter f : filters) {
      if (f.keep()) {
        hasKeep = true;
        kept |= f.matches(p);
      } else if (f.matches(p)) {
        return false;
      }
    }
    return !hasKeep || kept;
  }

  /**
   * Translates a glob to a regular expression over a whole path. {@code **} matches any text, and a
   * {@code **} followed by a slash also matches no directory at all. {@code *} matches within one
   * path segment, and {@code ?} matches one character that is not a slash.
   */
  static Pattern globRegex(String glob) {
    StringBuilder sb = new StringBuilder("^");
    for (int i = 0; i < glob.length(); i++) {
      char ch = glob.charAt(i);
      if (ch == '*') {
        if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
          i++;
          if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
            i++;
            sb.append("(?:.*/)?");
          } else {
            sb.append(".*");
          }
        } else {
          sb.append("[^/]*");
        }
      } else if (ch == '?') {
        sb.append("[^/]");
      } else {
        sb.append(Pattern.quote(String.valueOf(ch)));
      }
    }
    return Pattern.compile(sb.append('$').toString());
  }
}
