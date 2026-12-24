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
    return builder(name, syntax, expression).build();
  }

  /** A builder starting from the defaults of {@link #of}, with no group and no field. */
  public static Builder builder(String name, Syntax syntax, String expression) {
    return new Builder(name, syntax, expression);
  }

  /** A builder starting from this definition. */
  public Builder toBuilder() {
    return builder(name, syntax, expression)
        .group(group)
        .tool(tool)
        .field(field)
        .resultFilter(resultFilter)
        .priority(priority)
        .enabled(enabled)
        .version(version);
  }

  /** This definition with another version. */
  public PatternDef withVersion(int newVersion) {
    return toBuilder().version(newVersion).build();
  }

  /** Builds a {@link PatternDef} by naming the parts that differ from the defaults. */
  public static final class Builder {
    private String name;
    private final Syntax syntax;
    private final String expression;
    private String group;
    private String tool = "*";
    private String field;
    private ResultFilter resultFilter = ResultFilter.ANY;
    private int priority;
    private boolean enabled = true;
    private int version = 1;

    private Builder(String name, Syntax syntax, String expression) {
      this.name = name;
      this.syntax = syntax;
      this.expression = expression;
    }

    public Builder name(String value) {
      name = value;
      return this;
    }

    public Builder group(String value) {
      group = value;
      return this;
    }

    public Builder tool(String value) {
      tool = value;
      return this;
    }

    public Builder field(String value) {
      field = value;
      return this;
    }

    public Builder resultFilter(ResultFilter value) {
      resultFilter = value;
      return this;
    }

    public Builder priority(int value) {
      priority = value;
      return this;
    }

    public Builder enabled(boolean value) {
      enabled = value;
      return this;
    }

    public Builder version(int value) {
      version = value;
      return this;
    }

    public PatternDef build() {
      return new PatternDef(
          name, group, tool, syntax, expression, field, resultFilter, priority, enabled, version);
    }
  }
}
