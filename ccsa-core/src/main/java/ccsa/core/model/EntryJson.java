package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Serializes a typed {@link Entry} back to JSON. The result starts from a copy of the source object
 * and overwrites every mapped field with the value held by the typed model. Fields the model does
 * not map are therefore kept unchanged, and a mapping that drops or alters a mapped value shows up
 * as a difference from the source.
 *
 * <p>A mapped field is written only when the source object has it, so the output has the same set
 * of keys as the source.
 */
final class EntryJson {

  /** CC writes timestamps with millisecond precision, always with a trailing {@code Z}. */
  private static final DateTimeFormatter TIMESTAMP =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private EntryJson() {}

  static ObjectNode toJson(Entry e) {
    ObjectNode out = e.raw().deepCopy();
    EntryHeader h = e.header();
    str(out, "type", h.type());
    str(out, "uuid", h.uuid());
    str(out, "parentUuid", h.parentUuid());
    str(out, "sessionId", h.sessionId());
    timestamp(out, "timestamp", h.timestamp());
    str(out, "cwd", h.cwd());
    str(out, "gitBranch", h.gitBranch());
    str(out, "version", h.version());
    bool(out, "isSidechain", h.isSidechain());
    str(out, "agentId", h.agentId());

    switch (e) {
      case UserEntry u -> {
        message(out, u.message());
      }
      case AssistantEntry a -> message(out, a.message());
      case SystemEntry s -> str(out, "subtype", s.subtype());
      case SummaryEntry s -> {
        str(out, "summary", s.summary());
        str(out, "leafUuid", s.leafUuid());
      }
      case UnknownEntry u -> {
        // Only the header is mapped; everything else stays as in the source.
      }
    }
    return out;
  }

  private static void message(ObjectNode out, Message m) {
    JsonNode raw = out.get("message");
    if (raw == null) {
      return;
    }
    if (!raw.isObject()) {
      // The model has no message for it: write null, so the loss is visible.
      out.putNull("message");
      return;
    }
    ObjectNode o = (ObjectNode) raw.deepCopy();
    str(o, "role", m.role());
    str(o, "id", m.id());
    str(o, "model", m.model());
    if (o.has("usage")) {
      o.set("usage", usage(m.usage(), o.get("usage")));
    }
    JsonNode content = o.get("content");
    if (content != null && content.isTextual()) {
      o.put("content", m.content().isEmpty() ? null : text(m.content().get(0)));
    } else if (content != null && content.isArray()) {
      ArrayNode arr = JsonNodeFactory.instance.arrayNode();
      for (ContentBlock b : m.content()) {
        arr.add(block(b));
      }
      o.set("content", arr);
    } else if (content != null && !content.isNull()) {
      // A non-array, non-string content has no typed form: write an empty list so the loss shows.
      o.set("content", JsonNodeFactory.instance.arrayNode());
    }
    out.set("message", o);
  }

  private static String text(ContentBlock b) {
    return b instanceof TextBlock t ? t.text() : null;
  }

  private static JsonNode usage(TokenUsage u, JsonNode raw) {
    if (!raw.isObject()) {
      return raw;
    }
    ObjectNode o = (ObjectNode) raw.deepCopy();
    num(o, "input_tokens", u.input());
    num(o, "output_tokens", u.output());
    num(o, "cache_read_input_tokens", u.cacheRead());
    num(o, "cache_creation_input_tokens", u.cacheCreation());
    return o;
  }

  private static JsonNode block(ContentBlock b) {
    if (b instanceof UnknownBlock u && u.wrapped()) {
      // Re-emit the original non-object element, not the {"value": ...} wrapper.
      return u.raw().get("value").deepCopy();
    }
    ObjectNode o = b.raw().deepCopy();
    switch (b) {
      case TextBlock t -> {
        if (!o.path("text").isNull()) {
          str(o, "text", t.text());
        }
      }
      case ThinkingBlock t -> str(o, "thinking", t.thinking());
      case ToolUseBlock t -> {
        str(o, "id", t.id());
        str(o, "name", t.name());
        if (o.has("input")) {
          o.set(
              "input",
              t.input() == null ? JsonNodeFactory.instance.nullNode() : t.input().deepCopy());
        }
      }
      case ToolResultBlock t -> {
        str(o, "tool_use_id", t.toolUseId());
        if (o.has("content")) {
          o.set(
              "content",
              t.content() == null ? JsonNodeFactory.instance.nullNode() : t.content().deepCopy());
        }
        bool(o, "is_error", t.isError());
      }
      case ImageBlock t -> {
        // Nothing mapped beyond the raw object.
      }
      case UnknownBlock t -> {
        // Nothing mapped beyond the raw object.
      }
    }
    return o;
  }

  private static void str(ObjectNode o, String key, String value) {
    if (o.has(key)) {
      o.put(key, value);
    }
  }

  private static void bool(ObjectNode o, String key, boolean value) {
    if (o.has(key)) {
      o.put(key, value);
    }
  }

  private static void num(ObjectNode o, String key, long value) {
    if (o.has(key)) {
      o.put(key, value);
    }
  }

  private static void timestamp(ObjectNode o, String key, Instant value) {
    if (o.has(key)) {
      if (value == null) {
        o.putNull(key);
      } else {
        o.put(key, TIMESTAMP.format(value));
      }
    }
  }
}
