package ccsa.fixtures.redact;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic redaction of Claude Code session JSONL lines.
 *
 * <p>Each line is parsed as JSON and only string <em>values</em> are redacted; keys, order and
 * structural fields ({@link #STRUCTURAL_FIELDS}) are kept as they are. A line that does not parse
 * (for example a truncated last line) is redacted as plain text so that truncation fixtures stay
 * truncated.
 *
 * <p>Within one instance, the same secret always gets the same placeholder ({@code
 * <REDACTED:kind:N>}), so cross-references stay consistent. Use one instance per run.
 *
 * <p>The regex pack is {@link #RULES}; it is deliberately free of ccsa-core so the display/export
 * redaction pack can reuse it.
 */
public final class Redactor {

  /** Fields whose values are identifiers or timestamps and must never be changed. */
  public static final Set<String> STRUCTURAL_FIELDS =
      Set.of(
          "uuid",
          "parentUuid",
          "sessionId",
          "id",
          "tool_use_id",
          "timestamp",
          "type",
          "version",
          "agentId");

  private static final ObjectMapper MAPPER =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private static final String ZERO_ACCOUNT_UUID = "00000000-0000-4000-8000-00000000000a";
  private static final String ZERO_ORGANIZATION_UUID = "00000000-0000-4000-8000-00000000000b";

  /**
   * Fields identifying the author's account or organization (a UUID or an array of UUIDs), mapped
   * to the fixed UUID that replaces them.
   */
  private static final Map<String, String> IDENTITY_FIELDS =
      Map.of(
          "accountUuid", ZERO_ACCOUNT_UUID,
          "organizationUuid", ZERO_ORGANIZATION_UUID,
          "preCompactOrganizations", ZERO_ORGANIZATION_UUID);

  /**
   * An identity field written as text: a truncated line, or JSON quoted inside a string. Group 1 is
   * the field name, group 2 the UUID. Only the first element of an array is matched.
   */
  private static final Pattern IDENTITY_TEXT =
      Pattern.compile(
          "("
              + String.join("|", IDENTITY_FIELDS.keySet())
              + ")\\\\*\"\\s*:\\s*\\[?\\s*\\\\*\""
              + "([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})");

  /** A secret-matching regex. {@code group} is the part of the match to replace. */
  public record Rule(String name, Pattern pattern, int group, String kind) {}

  /** The secret regex pack. Order matters: more specific rules come first. */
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
          new Rule(
              "env-secret-quoted",
              Pattern.compile(
                  "\\b([A-Z0-9_]*(?:SECRET|TOKEN|PASSWORD|KEY|CREDENTIAL)[A-Z0-9_]*)=\\\\?[\"']([^\"'\\\\\\r\\n<$][^\"'\\\\\\r\\n<]{5,})"),
              2,
              "env"),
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

  private final Map<String, String> paths;
  private final Map<String, String> literals;
  private final Map<String, String> placeholders = new HashMap<>();
  private final Map<String, Integer> kindCounters = new HashMap<>();
  private final Map<String, Integer> counts = new TreeMap<>();

  /**
   * @param paths path rewrites, applied first (see {@link #homeMapping}); longest source first
   * @param literals extra literal replacements (company or project names, hostnames)
   */
  public Redactor(Map<String, String> paths, Map<String, String> literals) {
    this.paths = longestFirst(paths);
    this.literals = longestFirst(literals);
  }

  /**
   * Path rewrites for a home directory: {@code /home/alice} becomes {@code /home/user}, and the
   * encoded project directory name ({@code -home-alice} for {@code /home/alice}) follows it.
   */
  public static Map<String, String> homeMapping(String fromHome, String toHome) {
    Map<String, String> m = new LinkedHashMap<>();
    m.put(fromHome, toHome);
    m.put(encodeCwd(fromHome), encodeCwd(toHome));
    return m;
  }

  /** Claude Code's project directory encoding: {@code /} becomes {@code -}. */
  public static String encodeCwd(String absolutePath) {
    return absolutePath.replace('/', '-');
  }

  /** Redacts one JSONL line (without its line terminator). */
  public String redactLine(String line) {
    if (line.isBlank()) {
      return line;
    }
    JsonNode root;
    try {
      root = MAPPER.readTree(line);
    } catch (JsonProcessingException e) {
      return redactText(line);
    }
    if (root == null || root.isMissingNode()) {
      return redactText(line);
    }
    try {
      return MAPPER.writeValueAsString(redactNode(root));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot re-serialize redacted JSON line", e);
    }
  }

  /**
   * Redacts free text: path rewrites, literal replacements, account and organization UUIDs, then
   * the secret regex pack.
   */
  public String redactText(String text) {
    String out = replaceLiterals(text, paths, "path");
    out = replaceLiterals(out, literals, "literal");
    out = replaceIdentities(out);
    for (Rule rule : RULES) {
      out = applyRule(out, rule);
    }
    return out;
  }

  /** Number of replacements per rule name so far in this run. */
  public Map<String, Integer> counts() {
    return Collections.unmodifiableMap(counts);
  }

  private JsonNode redactNode(JsonNode node) {
    if (node.isObject()) {
      ObjectNode out = MAPPER.createObjectNode();
      Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> field = fields.next();
        String key = field.getKey();
        // Keys can carry paths (e.g. trackedFileBackups, _user/ dirs), so they are redacted too.
        boolean structural = STRUCTURAL_FIELDS.contains(key);
        String outKey = structural ? key : redactText(key);
        String identity = IDENTITY_FIELDS.get(key);
        JsonNode value =
            structural
                ? field.getValue()
                : identity != null
                    ? redactIdentity(field.getValue(), identity)
                    : redactNode(field.getValue());
        out.set(outKey, value);
      }
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = MAPPER.createArrayNode();
      for (JsonNode child : node) {
        out.add(redactNode(child));
      }
      return out;
    }
    if (node.isTextual()) {
      return TextNode.valueOf(redactText(node.textValue()));
    }
    return node;
  }

  private JsonNode redactIdentity(JsonNode node, String replacement) {
    if (node.isArray()) {
      ArrayNode out = MAPPER.createArrayNode();
      for (JsonNode child : node) {
        out.add(redactIdentity(child, replacement));
      }
      return out;
    }
    if (!node.isTextual()) {
      return redactNode(node);
    }
    if (!node.textValue().equals(replacement)) {
      counts.merge("identity", 1, Integer::sum);
    }
    return TextNode.valueOf(replacement);
  }

  private String replaceIdentities(String text) {
    Matcher m = IDENTITY_TEXT.matcher(text);
    StringBuilder sb = new StringBuilder(text.length());
    int last = 0;
    while (m.find()) {
      String replacement = IDENTITY_FIELDS.get(m.group(1));
      if (!m.group(2).equals(replacement)) {
        sb.append(text, last, m.start(2)).append(replacement);
        last = m.end(2);
        counts.merge("identity", 1, Integer::sum);
      }
    }
    if (last == 0) {
      return text;
    }
    sb.append(text, last, text.length());
    return sb.toString();
  }

  private String replaceLiterals(String text, Map<String, String> map, String rule) {
    String out = text;
    for (Map.Entry<String, String> e : map.entrySet()) {
      String from = e.getKey();
      int idx = out.indexOf(from);
      if (from.isEmpty() || idx < 0) {
        continue;
      }
      StringBuilder sb = new StringBuilder(out.length());
      int last = 0;
      while (idx >= 0) {
        sb.append(out, last, idx).append(e.getValue());
        last = idx + from.length();
        counts.merge(rule, 1, Integer::sum);
        idx = out.indexOf(from, last);
      }
      sb.append(out, last, out.length());
      out = sb.toString();
    }
    return out;
  }

  private String applyRule(String text, Rule rule) {
    Matcher m = rule.pattern().matcher(text);
    StringBuilder sb = new StringBuilder(text.length());
    int last = 0;
    while (m.find()) {
      int start = m.start(rule.group());
      int end = m.end(rule.group());
      sb.append(text, last, start).append(placeholder(rule.kind(), text.substring(start, end)));
      last = end;
      counts.merge(rule.name(), 1, Integer::sum);
    }
    if (last == 0) {
      return text;
    }
    sb.append(text, last, text.length());
    return sb.toString();
  }

  private String placeholder(String kind, String secret) {
    return placeholders.computeIfAbsent(
        kind + '\u0000' + secret,
        k -> {
          int n = kindCounters.merge(kind, 1, Integer::sum);
          return "<REDACTED:" + kind + ":" + n + ">";
        });
  }

  private static Map<String, String> longestFirst(Map<String, String> map) {
    List<String> keys = new ArrayList<>(map.keySet());
    keys.sort(
        Comparator.comparingInt(String::length)
            .reversed()
            .thenComparing(Comparator.naturalOrder()));
    Map<String, String> out = new LinkedHashMap<>();
    for (String k : keys) {
      out.put(k, map.get(k));
    }
    return out;
  }
}
