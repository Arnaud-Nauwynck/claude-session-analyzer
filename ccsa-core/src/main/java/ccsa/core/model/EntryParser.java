package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps one parsed JSONL object onto the typed {@link Entry} model. Deterministic and free of I/O:
 * the same object always gives an equal result.
 */
public final class EntryParser {

  private EntryParser() {}

  /** Types one entry. {@code raw} is kept as-is in the result; nothing is dropped. */
  public static Entry parse(ObjectNode raw, SourcePos pos) {
    EntryHeader h = header(raw, pos);
    if (h.type() == null) {
      return new UnknownEntry(h);
    }
    return switch (h.type()) {
      case "user" -> new UserEntry(h, parseMessage(raw.get("message")), raw.get("toolUseResult"));
      case "assistant" -> new AssistantEntry(h, parseMessage(raw.get("message")));
      case "system" -> new SystemEntry(h, text(raw, "subtype"), raw.get("compactMetadata"));
      case "summary" -> new SummaryEntry(h, text(raw, "summary"), text(raw, "leafUuid"));
      default -> new UnknownEntry(h);
    };
  }

  /** Types one content block. A non-object element becomes an {@link UnknownBlock}. */
  public static ContentBlock parseBlock(JsonNode node) {
    ObjectNode raw;
    if (node instanceof ObjectNode o) {
      raw = o;
    } else {
      raw = new ObjectNode(JsonNodeFactory.instance);
      raw.set("value", node);
      return new UnknownBlock(null, raw, true);
    }
    String type = text(raw, "type");
    if (type == null) {
      return new UnknownBlock(null, raw);
    }
    return switch (type) {
      case "text" -> new TextBlock(text(raw, "text"), raw);
      case "thinking" -> new ThinkingBlock(text(raw, "thinking"), raw);
      case "tool_use" ->
          new ToolUseBlock(text(raw, "id"), text(raw, "name"), raw.get("input"), raw);
      case "tool_result" ->
          new ToolResultBlock(
              text(raw, "tool_use_id"),
              raw.get("content"),
              raw.path("is_error").asBoolean(false),
              raw);
      case "image" -> new ImageBlock(raw);
      default -> new UnknownBlock(type, raw);
    };
  }

  static EntryHeader header(ObjectNode raw, SourcePos pos) {
    return new EntryHeader(
        text(raw, "type"),
        text(raw, "uuid"),
        text(raw, "parentUuid"),
        text(raw, "sessionId"),
        parseInstant(text(raw, "timestamp")),
        text(raw, "cwd"),
        text(raw, "gitBranch"),
        text(raw, "version"),
        raw.path("isSidechain").asBoolean(false),
        text(raw, "agentId"),
        pos,
        raw);
  }

  /** A missing or null {@code message} gives an empty {@link Message}, never null. */
  static Message parseMessage(JsonNode m) {
    if (m == null || !m.isObject()) {
      return new Message(null, null, null, TokenUsage.ZERO, List.of());
    }
    List<ContentBlock> blocks = new ArrayList<>();
    JsonNode content = m.get("content");
    if (content != null && content.isTextual()) {
      ObjectNode asBlock = new ObjectNode(JsonNodeFactory.instance);
      asBlock.put("type", "text");
      asBlock.put("text", content.textValue());
      blocks.add(new TextBlock(content.textValue(), asBlock));
    } else if (content != null && content.isArray()) {
      for (JsonNode b : content) {
        blocks.add(parseBlock(b));
      }
    }
    return new Message(
        text(m, "role"), text(m, "id"), text(m, "model"), TokenUsage.from(m.get("usage")), blocks);
  }

  private static String text(JsonNode node, String field) {
    JsonNode v = node.get(field);
    return v == null || v.isNull() ? null : v.asText();
  }

  private static Instant parseInstant(String s) {
    if (s == null) {
      return null;
    }
    try {
      return Instant.parse(s);
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
