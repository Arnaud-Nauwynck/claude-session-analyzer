package ccsa.cli;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds and removes the {@code ccsa-hook} entries in the text of a Claude Code {@code
 * settings.json}. Only the value of the top-level {@code hooks} key is rewritten; every other
 * character of the file is kept.
 *
 * <p>A hook entry is ours when its command is a single (possibly quoted) path to a file named
 * {@code ccsa-hook}. Commands with arguments, pipes or variable assignments are the user's own.
 */
final class HooksSettings {

  /** The events to register, each with its matcher (empty: none). */
  private static final String[][] EVENTS = {
    {"PreToolUse", "Bash"},
    {"PostToolUse", "Bash"},
    {"PostToolUseFailure", "Bash"},
    {"SessionStart", ""},
    {"SessionEnd", ""},
  };

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  private static final Pattern INDENT = Pattern.compile("(?m)^([ \t]+)\"");
  private static final Pattern PLAIN_PATH = Pattern.compile("[A-Za-z0-9_./:@+-]+");

  private HooksSettings() {}

  /** The settings with exactly one entry per event running {@code hookPath}. */
  static String install(String text, String hookPath) throws IOException {
    String source = text.isBlank() ? "{}\n" : text;
    ObjectNode hooks = hooks(source);
    ObjectNode updated = hooks.deepCopy();
    String command = quote(hookPath);
    for (String[] event : EVENTS) {
      install(updated, event[0], event[1], command);
    }
    return updated.equals(hooks) ? text : replaceHooks(source, updated);
  }

  /** The settings without any of our entries; the given text if there is none. */
  static String uninstall(String text) throws IOException {
    if (text.isBlank()) {
      return text;
    }
    ObjectNode hooks = hooks(text);
    ObjectNode updated = hooks.deepCopy();
    List<String> events = new ArrayList<>();
    updated.fieldNames().forEachRemaining(events::add);
    for (String event : events) {
      if (updated.get(event) instanceof ArrayNode groups) {
        removeOurs(updated, event, groups);
      }
    }
    return updated.equals(hooks) ? text : replaceHooks(text, updated);
  }

  private static void install(ObjectNode hooks, String event, String matcher, String command)
      throws IOException {
    JsonNode existing = hooks.get(event);
    if (existing != null) {
      if (!(existing instanceof ArrayNode groups)) {
        throw new IOException("hooks." + event + " is not an array");
      }
      if (isInstalled(groups, matcher, command)) {
        return;
      }
      removeOurs(hooks, event, groups);
    }
    ArrayNode groups = hooks.get(event) instanceof ArrayNode array ? array : hooks.putArray(event);
    ObjectNode group = groups.addObject();
    if (!matcher.isEmpty()) {
      group.put("matcher", matcher);
    }
    group.putArray("hooks").addObject().put("type", "command").put("command", command);
  }

  /** Whether our only entry of the event is already the wanted one. */
  private static boolean isInstalled(ArrayNode groups, String matcher, String command) {
    int ours = 0;
    boolean wanted = false;
    for (JsonNode group : groups) {
      for (JsonNode hook : group.path("hooks")) {
        if (isOurs(hook)) {
          ours++;
          wanted =
              command.equals(hook.path("command").asText())
                  && matcher.equals(group.path("matcher").asText(""));
        }
      }
    }
    return ours == 1 && wanted;
  }

  /** Drops our entries, and the groups and event that only held them. */
  private static void removeOurs(ObjectNode hooks, String event, ArrayNode groups) {
    boolean removed = false;
    for (Iterator<JsonNode> all = groups.iterator(); all.hasNext(); ) {
      if (all.next().get("hooks") instanceof ArrayNode entries) {
        boolean found = false;
        for (Iterator<JsonNode> it = entries.iterator(); it.hasNext(); ) {
          if (isOurs(it.next())) {
            it.remove();
            found = true;
          }
        }
        if (found && entries.isEmpty()) {
          all.remove();
        }
        removed |= found;
      }
    }
    if (removed && groups.isEmpty()) {
      hooks.remove(event);
    }
  }

  private static boolean isOurs(JsonNode hook) {
    String path = unquote(hook.path("command").asText());
    if (path == null) {
      return false;
    }
    return isHookName(path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1));
  }

  static boolean isHookName(String fileName) {
    return fileName.equals("ccsa-hook") || fileName.equals("ccsa-hook.exe");
  }

  /** The path as a shell word. */
  static String quote(String path) {
    return PLAIN_PATH.matcher(path).matches() ? path : "'" + path.replace("'", "'\\''") + "'";
  }

  /** The command as one shell word without its quotes, or null if it is more than that. */
  private static String unquote(String command) {
    String text = command.strip();
    StringBuilder word = new StringBuilder();
    char quote = 0;
    boolean escaped = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (escaped) {
        // a backslash only escapes a quote here, otherwise it is a Windows path separator
        if (c != '\'') {
          word.append('\\');
        }
        word.append(c);
        escaped = false;
      } else if (quote != 0) {
        if (c == quote) {
          quote = 0;
        } else {
          word.append(c);
        }
      } else if (c == '\'' || c == '"') {
        quote = c;
      } else if (c == '\\') {
        escaped = true;
      } else if (Character.isWhitespace(c) || ";|&<>()`#".indexOf(c) >= 0) {
        return null;
      } else {
        word.append(c);
      }
    }
    return quote == 0 && !escaped && !word.isEmpty() ? word.toString() : null;
  }

  /** The {@code hooks} object of the settings, empty if there is none. */
  private static ObjectNode hooks(String text) throws IOException {
    JsonNode root = MAPPER.readTree(text);
    if (root == null || !root.isObject()) {
      throw new IOException("settings are not a JSON object");
    }
    JsonNode hooks = root.get("hooks");
    if (hooks == null || hooks.isNull()) {
      return MAPPER.createObjectNode();
    }
    if (hooks instanceof ObjectNode object) {
      return object;
    }
    throw new IOException("\"hooks\" is not a JSON object");
  }

  /** Rewrites, inserts or (when empty) removes the top-level {@code hooks} member. */
  private static String replaceHooks(String text, ObjectNode hooks) throws IOException {
    int keyStart = -1;
    int valueStart = -1;
    int valueEnd = -1;
    try (JsonParser parser = MAPPER.createParser(text)) {
      parser.nextToken();
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        boolean found = "hooks".equals(parser.currentName());
        int key = (int) parser.currentTokenLocation().getCharOffset();
        JsonToken value = parser.nextToken();
        int start = (int) parser.currentTokenLocation().getCharOffset();
        parser.skipChildren();
        if (found) {
          keyStart = key;
          valueStart = start;
          valueEnd =
              value == JsonToken.VALUE_NULL
                  ? start + "null".length()
                  : (int) parser.currentTokenLocation().getCharOffset() + 1;
        }
      }
    }
    String newline = text.contains("\r\n") ? "\r\n" : "\n";
    Matcher indented = INDENT.matcher(text);
    String indent = indented.find() ? indented.group(1) : "  ";
    StringBuilder value = new StringBuilder();
    write(value, hooks, newline, indent, indent);

    if (keyStart < 0) {
      if (hooks.isEmpty()) {
        return text;
      }
      int close = text.lastIndexOf('}');
      int last = previous(text, close);
      String member = newline + indent + "\"hooks\": " + value;
      return text.charAt(last) == '{'
          ? text.substring(0, last + 1) + member + newline + text.substring(close)
          : text.substring(0, last + 1) + "," + member + text.substring(last + 1);
    }
    if (!hooks.isEmpty()) {
      return text.substring(0, valueStart) + value + text.substring(valueEnd);
    }
    int before = previous(text, keyStart);
    if (text.charAt(before) == ',') {
      return text.substring(0, before) + text.substring(valueEnd);
    }
    int after = next(text, valueEnd);
    return text.charAt(after) == ','
        ? text.substring(0, keyStart) + text.substring(next(text, after + 1))
        : text.substring(0, before + 1) + text.substring(after);
  }

  private static int previous(String text, int index) {
    int i = index - 1;
    while (Character.isWhitespace(text.charAt(i))) {
      i--;
    }
    return i;
  }

  private static int next(String text, int index) {
    int i = index;
    while (Character.isWhitespace(text.charAt(i))) {
      i++;
    }
    return i;
  }

  /** Pretty-prints like Claude Code does: {@code "key": value}, one element per line. */
  private static void write(
      StringBuilder out, JsonNode node, String newline, String indent, String margin)
      throws IOException {
    if (!node.isContainerNode() || node.isEmpty()) {
      out.append(MAPPER.writeValueAsString(node));
      return;
    }
    String inner = margin + indent;
    out.append(node.isObject() ? '{' : '[');
    String separator = "";
    if (node instanceof ObjectNode object) {
      for (Map.Entry<String, JsonNode> field : object.properties()) {
        out.append(separator).append(newline).append(inner);
        out.append(MAPPER.writeValueAsString(field.getKey())).append(": ");
        write(out, field.getValue(), newline, indent, inner);
        separator = ",";
      }
    } else {
      for (JsonNode element : node) {
        out.append(separator).append(newline).append(inner);
        write(out, element, newline, indent, inner);
        separator = ",";
      }
    }
    out.append(newline).append(margin).append(node.isObject() ? '}' : ']');
  }
}
