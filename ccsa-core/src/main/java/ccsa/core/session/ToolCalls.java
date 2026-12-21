package ccsa.core.session;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.Entry;
import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.ToolUseBlock;
import ccsa.core.model.UserEntry;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pairs the {@code tool_use} blocks of a session with their {@code tool_result} blocks. */
public final class ToolCalls {

  /** Text Claude Code writes when the user interrupts a request. */
  public static final String INTERRUPTED_TEXT = "[Request interrupted by user";

  /** Text of a tool result when the user rejects the tool use. */
  public static final String REJECTED_TEXT = "The user doesn't want to proceed with this tool use";

  private ToolCalls() {}

  /**
   * The tool calls of a session, in the order of their {@code tool_use} (orphan results at the
   * place of their entry). Pairing spans subagents: ids are matched within the whole session.
   */
  public static List<ToolCall> pair(Session session) {
    List<ToolCall> out = new ArrayList<>();
    // toolUseId -> index in out, for calls still waiting for their result
    Map<String, Integer> pending = new LinkedHashMap<>();
    for (SessionEntry se : session.entries()) {
      Entry e = se.entry();
      if (e instanceof AssistantEntry a) {
        for (ContentBlock b : a.message().content()) {
          if (b instanceof ToolUseBlock use) {
            pending.put(use.id(), out.size());
            out.add(
                new ToolCall(
                    use.id(),
                    use.name(),
                    use.input(),
                    null,
                    ToolCall.Status.ORPHAN,
                    null,
                    se.agentId(),
                    e.uuid(),
                    null,
                    a.message().id(),
                    e.timestamp(),
                    null,
                    e.pos(),
                    null,
                    null));
          }
        }
      } else if (e instanceof UserEntry u) {
        boolean interrupted = false;
        for (ContentBlock b : u.message().content()) {
          if (b instanceof ToolResultBlock r) {
            Integer idx = pending.remove(r.toolUseId());
            if (idx == null) {
              out.add(orphanResult(r, se, u));
            } else {
              out.set(idx, paired(out.get(idx), r, u));
            }
          } else if (b instanceof TextBlock t && t.text().contains(INTERRUPTED_TEXT)) {
            interrupted = true;
          }
        }
        if (interrupted) {
          interruptPending(pending, out, se.agentId());
        }
      }
    }
    return List.copyOf(out);
  }

  private static ToolCall paired(ToolCall use, ToolResultBlock r, UserEntry u) {
    Duration latency =
        use.timestamp() != null && u.timestamp() != null
            ? Duration.between(use.timestamp(), u.timestamp())
            : null;
    return new ToolCall(
        use.toolUseId(),
        use.name(),
        use.input(),
        r,
        statusOf(r),
        latency,
        use.agentId(),
        use.entryUuid(),
        u.uuid(),
        use.assistantMessageId(),
        use.timestamp(),
        u.timestamp(),
        use.usePos(),
        u.pos(),
        u.toolUseResult());
  }

  private static ToolCall orphanResult(ToolResultBlock r, SessionEntry se, UserEntry u) {
    return new ToolCall(
        r.toolUseId(),
        null,
        null,
        r,
        ToolCall.Status.ORPHAN,
        null,
        se.agentId(),
        u.uuid(),
        u.uuid(),
        null,
        null,
        u.timestamp(),
        null,
        u.pos(),
        u.toolUseResult());
  }

  /** Marks the calls of one agent that still wait for a result as interrupted. */
  private static void interruptPending(
      Map<String, Integer> pending, List<ToolCall> out, String agentId) {
    Iterator<Integer> it = pending.values().iterator();
    while (it.hasNext()) {
      int idx = it.next();
      ToolCall call = out.get(idx);
      if (Objects.equals(call.agentId(), agentId)) {
        out.set(idx, call.withStatus(ToolCall.Status.INTERRUPTED));
        it.remove();
      }
    }
  }

  /**
   * The outcome of a call from its result: interruption or rejection first, then {@code is_error}.
   */
  static ToolCall.Status statusOf(ToolResultBlock r) {
    String text = textOf(r.content());
    if (text.contains(INTERRUPTED_TEXT) || text.contains(REJECTED_TEXT)) {
      return ToolCall.Status.INTERRUPTED;
    }
    return r.isError() ? ToolCall.Status.ERROR : ToolCall.Status.OK;
  }

  /** The text of a tool result payload: a string, or the text blocks of an array. */
  static String textOf(JsonNode content) {
    if (content == null) {
      return "";
    }
    if (content.isTextual()) {
      return content.asText();
    }
    if (content.isArray()) {
      StringBuilder sb = new StringBuilder();
      for (JsonNode element : content) {
        JsonNode text = element.get("text");
        if (text != null && text.isTextual()) {
          sb.append(text.asText()).append('\n');
        }
      }
      return sb.toString();
    }
    return "";
  }
}
