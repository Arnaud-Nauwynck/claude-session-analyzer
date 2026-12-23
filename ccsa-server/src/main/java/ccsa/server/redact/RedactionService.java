package ccsa.server.redact;

import ccsa.core.redact.SecretMasker;
import ccsa.core.redact.SecretRules;
import ccsa.server.config.CcsaProperties;
import ccsa.server.config.RedactionProperties;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/**
 * Applies secret redaction to text leaving the server (JSON responses and exports). It is applied
 * here at the API boundary, never to the database. Thinking blocks are not stored, and the {@code
 * showThinking} switch only reports the opt-in state to the UI.
 */
@Component
public class RedactionService {

  private final boolean enabled;
  private final boolean showThinking;
  private final SecretMasker masker;
  private final List<String> ruleNames;
  private final int extraPatternCount;

  /** Matches replaced per rule name since startup (every active rule present, possibly 0). */
  private final Map<String, LongAdder> matchCounts = new ConcurrentHashMap<>();

  public RedactionService(CcsaProperties props, RedactionProperties redaction) {
    this.enabled = redaction.enabled();
    this.showThinking = props.showThinking();
    List<String> extra = redaction.extraPatterns() == null ? List.of() : redaction.extraPatterns();
    this.extraPatternCount = (int) extra.stream().filter(s -> s != null && !s.isBlank()).count();
    Set<String> disabled =
        redaction.disabledRules() == null ? Set.of() : Set.copyOf(redaction.disabledRules());
    this.masker = SecretMasker.withOptions(extra, disabled);
    this.ruleNames =
        SecretRules.withExtra(extra, disabled).stream().map(SecretRules.Rule::name).toList();
    if (enabled) {
      ruleNames.forEach(name -> matchCounts.put(name, new LongAdder()));
    }
  }

  /** Response header carrying the redaction state: {@code enabled} or {@code disabled}. */
  public static final String HEADER = "X-Ccsa-Redaction";

  /** Adds {@link #HEADER} to a response. */
  public ResponseEntity.BodyBuilder mark(ResponseEntity.BodyBuilder response) {
    return response.header(HEADER, enabled ? "enabled" : "disabled");
  }

  /** Whether secrets are masked. Off only when {@code ccsa.redaction.enabled=false}. */
  public boolean enabled() {
    return enabled;
  }

  /** Whether thinking block text may be shown (opt-in, {@code ccsa.show-thinking}). */
  public boolean showThinking() {
    return showThinking;
  }

  /** Names of the active rules, built-in first. Empty when redaction is disabled. */
  public List<String> ruleNames() {
    return enabled ? ruleNames : List.of();
  }

  /** The number of user-configured extra patterns. */
  public int extraPatternCount() {
    return extraPatternCount;
  }

  /** {@code text} with secrets masked when redaction is enabled; null stays null. */
  public String apply(String text) {
    if (!enabled) {
      return text;
    }
    Map<String, Integer> counts = new HashMap<>();
    String out = masker.mask(text, counts);
    counts.forEach((name, n) -> matchCounts.computeIfAbsent(name, k -> new LongAdder()).add(n));
    return out;
  }

  /**
   * Matches replaced per active rule since this server started, built-in rules first, rules with no
   * match included as 0. Empty when redaction is disabled. Counters are in memory only.
   */
  public Map<String, Long> matchCounts() {
    Map<String, Long> out = new LinkedHashMap<>();
    if (!enabled) {
      return out;
    }
    for (String name : ruleNames) {
      LongAdder adder = matchCounts.get(name);
      out.put(name, adder == null ? 0L : adder.sum());
    }
    return out;
  }

  /** Total matches replaced since startup across all active rules. */
  public long totalMatches() {
    return matchCounts().values().stream().mapToLong(Long::longValue).sum();
  }
}
