package ccsa.core.pattern;

/**
 * How a pattern's expression is read.
 *
 * <ul>
 *   <li>{@code RULE}: Claude Code permission-rule style, {@code Tool(specifier)}, such as {@code
 *       Bash(git commit:*)}, {@code Edit(src/**}{@code /*.java)} or {@code WebFetch(domain:x.com)}.
 *   <li>{@code GLOB}: a glob over the field value, {@code *} and {@code **} match any text.
 *   <li>{@code REGEX}: an RE2/J regular expression searched in the field value, or the PRD form
 *       {@code $.path =~ /regex/} evaluated on the tool call.
 *   <li>{@code JSONPATH}: {@code $.path OP literal} on the tool call, with OP one of {@code ==},
 *       {@code !=}, {@code =~}.
 * </ul>
 */
public enum Syntax {
  RULE,
  GLOB,
  REGEX,
  JSONPATH
}
