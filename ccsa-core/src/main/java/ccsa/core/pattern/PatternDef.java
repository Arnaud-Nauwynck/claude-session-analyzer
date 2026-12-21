package ccsa.core.pattern;

/**
 * A user-defined tool pattern, as written.
 *
 * @param name the unique name
 * @param group the optional group, a hierarchy shown in the UI as a path with {@code /}; or null
 * @param tool a glob over the tool name, alternatives separated by {@code |}: {@code Bash}, {@code
 *     mcp__jira__*}, {@code Edit|Write}; a RULE expression may override it
 * @param syntax how {@code expression} is read
 * @param expression the rule, glob, regex or JSONPath expression
 * @param field the input field matched, or null for the default of the tool
 * @param resultFilter the outcomes in scope
 * @param priority the priority; higher wins in {@link MatchMode#FIRST}
 * @param enabled whether the pattern takes part; disabled patterns are not compiled
 * @param version the version of the definition, for the editor
 */
public record PatternDef(
    String name,
    String group,
    String tool,
    Syntax syntax,
    String expression,
    String field,
    ResultFilter resultFilter,
    int priority,
    boolean enabled,
    int version) {

  /** A pattern on every tool and every outcome, enabled, priority 0, version 1. */
  public static PatternDef of(String name, Syntax syntax, String expression) {
    return new PatternDef(name, null, "*", syntax, expression, null, ResultFilter.ANY, 0, true, 1);
  }
}
