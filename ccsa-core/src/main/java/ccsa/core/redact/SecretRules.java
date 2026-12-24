package ccsa.core.redact;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The secret regex pack shared by display and export redaction. It is the same pack as the fixture
 * {@code redact} tool (ccsa-fixtures {@code Redactor.RULES}); a test keeps the two in step. Order
 * matters: more specific rules come first.
 */
public final class SecretRules {

  /**
   * A secret-matching regex. {@code group} is the part of the match to replace. A built-in rule has
   * a {@code pattern}; a user's rule has a {@code linear} RE2/J pattern instead, which cannot
   * backtrack.
   */
  public record Rule(
      String name, Pattern pattern, com.google.re2j.Pattern linear, int group, String kind) {

    Rule(String name, Pattern pattern, int group, String kind) {
      this(name, pattern, null, group, kind);
    }
  }

  /** Kind used for user-configured extra patterns. */
  public static final String CUSTOM_KIND = "custom";

  /** The built-in pack. */
  public static final List<Rule> RULES =
      List.of(
          new Rule(
              "private-key",
              Pattern.compile(
                  "-----BEGIN [A-Z ]*PRIVATE KEY-----(?:[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----|[\\s\\S]*)"),
              0,
              "key"),
          new Rule(
              "jwt",
              Pattern.compile("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}"),
              0,
              "token"),
          new Rule("bearer", Pattern.compile("Bearer\\s+([A-Za-z0-9._~+/=-]{8,})"), 1, "token"),
          new Rule("anthropic-key", Pattern.compile("sk-ant-[A-Za-z0-9_-]{10,}"), 0, "token"),
          new Rule("sk-key", Pattern.compile("sk-[A-Za-z0-9_-]{20,}"), 0, "token"),
          new Rule("github-token", Pattern.compile("gh[pousr]_[A-Za-z0-9]{20,}"), 0, "token"),
          new Rule("github-pat", Pattern.compile("github_pat_[A-Za-z0-9_]{20,}"), 0, "token"),
          new Rule(
              "slack-token",
              Pattern.compile("(?:xox[abeoprs]|xapp)-[A-Za-z0-9-]{10,}"),
              0,
              "token"),
          new Rule("aws-key", Pattern.compile("(?:AKIA|ASIA)[0-9A-Z]{16}"), 0, "token"),
          new Rule(
              "gcp-service-account-key",
              Pattern.compile("\"private_key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\""),
              1,
              "key"),
          new Rule(
              "azure-connection-string",
              Pattern.compile("(?i:AccountKey|SharedAccessKey|Password)=([A-Za-z0-9+/_=-]{16,})"),
              1,
              "token"),
          new Rule(
              "stripe-key",
              Pattern.compile("\\b(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{16,}"),
              0,
              "token"),
          new Rule("npm-token", Pattern.compile("\\bnpm_[A-Za-z0-9]{36}\\b"), 0, "token"),
          new Rule(
              "pypi-token",
              Pattern.compile("\\bpypi-AgEIcHlwaS5vcmc[A-Za-z0-9_-]{50,}"),
              0,
              "token"),
          new Rule(
              "db-url-password",
              Pattern.compile("[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s:/@\"'<>]+:([^\\s@/\"'<>]+)@"),
              1,
              "credential"),
          new Rule(
              "env-secret",
              Pattern.compile(
                  "\\b((?i:[A-Za-z0-9_]*(?:SECRET|TOKEN|PASSWORD|KEY|CREDENTIAL)[A-Za-z0-9_]*))=([^\\s\"'\\\\&;<]+)"),
              2,
              "env"),
          // As above with the value in quotes, possibly escaped as in JSON; upper case names only,
          // since attributes such as key="name" are common in markup.
          new Rule(
              "env-secret-quoted",
              Pattern.compile(
                  "\\b([A-Z0-9_]*(?:SECRET|TOKEN|PASSWORD|KEY|CREDENTIAL)[A-Z0-9_]*)=\\\\?[\"']([^\"'\\\\\\r\\n<$][^\"'\\\\\\r\\n<]{5,})"),
              2,
              "env"),
          // Heuristic for high-entropy values in key/value text such as JSON: the value must mix
          // letters and digits, which keeps long plain identifiers and placeholders out.
          new Rule(
              "high-entropy-secret",
              Pattern.compile(
                  "(?i)(?:secret|token|passw(?:or)?d|api[_-]?key|auth[_-]?key|access[_-]?key)[\"']?\\s*[:=]\\s*[\"']?(?=[A-Za-z0-9+/_=-]*[0-9])(?=[A-Za-z0-9+/_=-]*[A-Za-z])([A-Za-z0-9+/_=-]{24,})"),
              1,
              "secret"),
          new Rule(
              "email",
              Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"),
              0,
              "email"));

  private SecretRules() {}

  /**
   * Compiles user-configured extra patterns. Each one replaces its whole match with a {@code
   * custom} placeholder.
   *
   * @throws IllegalArgumentException when a pattern is not a valid regular expression
   */
  public static List<Rule> customRules(List<String> regexes) {
    List<Rule> out = new ArrayList<>();
    if (regexes == null) {
      return out;
    }
    for (int i = 0; i < regexes.size(); i++) {
      String regex = regexes.get(i);
      if (regex == null || regex.isBlank()) {
        continue;
      }
      try {
        out.add(
            new Rule(
                "custom-" + (i + 1), null, com.google.re2j.Pattern.compile(regex), 0, CUSTOM_KIND));
      } catch (com.google.re2j.PatternSyntaxException e) {
        throw new IllegalArgumentException(
            "invalid redaction pattern #" + (i + 1) + " (RE2 syntax): " + e.getDescription(), e);
      }
    }
    return out;
  }

  /** The built-in pack followed by the user's extra patterns. */
  public static List<Rule> withExtra(List<String> extraRegexes) {
    return withExtra(extraRegexes, Set.of());
  }

  /**
   * The built-in pack minus the rules named in {@code disabledBuiltIn}, followed by the user's
   * extra patterns. Unknown names are ignored.
   */
  public static List<Rule> withExtra(List<String> extraRegexes, Set<String> disabledBuiltIn) {
    List<Rule> out = new ArrayList<>();
    for (Rule rule : RULES) {
      if (disabledBuiltIn == null || !disabledBuiltIn.contains(rule.name())) {
        out.add(rule);
      }
    }
    out.addAll(customRules(extraRegexes));
    return List.copyOf(out);
  }

  /** The names of the built-in rules, in application order. */
  public static List<String> builtInNames() {
    return RULES.stream().map(Rule::name).toList();
  }
}
