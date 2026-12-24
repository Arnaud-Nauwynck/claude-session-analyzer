package ccsa.core.redact;

import ccsa.core.redact.SecretRules.Rule;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Masks secrets in free text for display and export. Stateless and thread-safe: each match becomes
 * {@code <REDACTED:kind>}, so the output does not depend on how many secrets came before.
 */
public final class SecretMasker {

  private final List<Rule> rules;

  /**
   * @param rules the rules to apply, in order
   */
  public SecretMasker(List<Rule> rules) {
    this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
  }

  /** A masker for the built-in pack plus the given extra patterns. */
  public static SecretMasker withExtraPatterns(List<String> extraRegexes) {
    return new SecretMasker(SecretRules.withExtra(extraRegexes));
  }

  /** A masker for the built-in pack minus {@code disabledRules}, plus the extra patterns. */
  public static SecretMasker withOptions(List<String> extraRegexes, Set<String> disabledRules) {
    return new SecretMasker(SecretRules.withExtra(extraRegexes, disabledRules));
  }

  /** The rules in application order. */
  public List<Rule> rules() {
    return rules;
  }

  /** Returns {@code text} with every secret replaced; null stays null. */
  public String mask(String text) {
    return mask(text, null);
  }

  /**
   * Returns {@code text} with every secret replaced; null stays null. When {@code matchCounts} is
   * not null, the number of replacements made by each rule (keyed by rule name) is added to it.
   */
  public String mask(String text, Map<String, Integer> matchCounts) {
    if (text == null || text.isEmpty()) {
      return text;
    }
    String out = text;
    for (Rule rule : rules) {
      out = apply(out, rule, matchCounts);
    }
    return out;
  }

  /** The successive matches of one rule in one text. */
  private interface Matches {
    boolean find();

    int start(int group);

    int end(int group);
  }

  private static Matches matches(Rule rule, String text) {
    if (rule.linear() != null) {
      com.google.re2j.Matcher m = rule.linear().matcher(text);
      return new Matches() {
        @Override
        public boolean find() {
          return m.find();
        }

        @Override
        public int start(int group) {
          return m.start(group);
        }

        @Override
        public int end(int group) {
          return m.end(group);
        }
      };
    }
    Matcher m = rule.pattern().matcher(text);
    return new Matches() {
      @Override
      public boolean find() {
        return m.find();
      }

      @Override
      public int start(int group) {
        return m.start(group);
      }

      @Override
      public int end(int group) {
        return m.end(group);
      }
    };
  }

  private static String apply(String text, Rule rule, Map<String, Integer> matchCounts) {
    Matches m = matches(rule, text);
    StringBuilder sb = null;
    int last = 0;
    int matches = 0;
    while (m.find()) {
      int start = m.start(rule.group());
      int end = m.end(rule.group());
      if (start < 0) {
        continue;
      }
      if (sb == null) {
        sb = new StringBuilder(text.length());
      }
      matches++;
      sb.append(text, last, start).append("<REDACTED:").append(rule.kind()).append('>');
      last = end;
    }
    if (matchCounts != null && matches > 0) {
      matchCounts.merge(rule.name(), matches, Integer::sum);
    }
    if (sb == null) {
      return text;
    }
    sb.append(text, last, text.length());
    return sb.toString();
  }
}
