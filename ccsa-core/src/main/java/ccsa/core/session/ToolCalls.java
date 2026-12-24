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
import java.util.HashMap;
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

  private static final LastResult<List<ToolCall>> PAIRED = new LastResult<>();

  private ToolCalls() {}

  /**
   * The tool calls of a session, in the order of their {@code tool_use} (orphan results at the
   * place of their entry). Pairing spans subagents: ids are matched within the whole session.
   */
  public static List<ToolCall> pair(Session session) {
    return PAIRED.get(session, session, () -> pairAll(session));
  }

  private static List<ToolCall> pairAll(Session session) {
    List<ToolCall> out = new ArrayList<>();
    // toolUseId -> index in out, for calls still waiting for their result
    Map<String, Integer> pending = new LinkedHashMap<>();
    // toolUseId -> index in out, for calls interrupted before their result: a result arriving
    // later is attached to its call (keeping the INTERRUPTED status) rather than becoming an orphan
    Map<String, Integer> interrupted = new LinkedHashMap<>();
    // The cwd a call starts in is that of the last user entry (prompt or result) of its agent: the
    // tool_use entry itself already carries the directory after a `cd` of its own command.
    Map<String, String> cwdByAgent = new HashMap<>();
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
                    null,
                    cwdByAgent.getOrDefault(se.agentId(), e.header().cwd())));
          }
        }
      } else if (e instanceof UserEntry u) {
        if (e.header().cwd() != null) {
          cwdByAgent.put(se.agentId(), e.header().cwd());
        }
        boolean markInterrupted = false;
        for (ContentBlock b : u.message().content()) {
          if (b instanceof ToolResultBlock r) {
            Integer idx = pending.remove(r.toolUseId());
            Integer lateIdx = idx == null ? interrupted.remove(r.toolUseId()) : null;
            if (idx != null) {
              out.set(idx, paired(out.get(idx), r, u));
            } else if (lateIdx != null) {
              ToolCall late = paired(out.get(lateIdx), r, u);
              out.set(lateIdx, late.withStatus(ToolCall.Status.INTERRUPTED));
            } else {
              out.add(orphanResult(r, se, u));
            }
          } else if (b instanceof TextBlock t
              && t.text().stripLeading().startsWith(INTERRUPTED_TEXT)) {
            markInterrupted = true;
          }
        }
        if (markInterrupted) {
          interruptPending(pending, interrupted, out, se.agentId());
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
        u.toolUseResult(),
        use.cwd());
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

  /**
   * Marks the calls of one agent that still wait for a result as interrupted; they move from {@code
   * pending} to {@code interrupted}, so that a late result can still attach to them.
   */
  private static void interruptPending(
      Map<String, Integer> pending,
      Map<String, Integer> interrupted,
      List<ToolCall> out,
      String agentId) {
    Iterator<Map.Entry<String, Integer>> it = pending.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, Integer> entry = it.next();
      int idx = entry.getValue();
      ToolCall call = out.get(idx);
      if (Objects.equals(call.agentId(), agentId)) {
        out.set(idx, call.withStatus(ToolCall.Status.INTERRUPTED));
        interrupted.put(entry.getKey(), idx);
        it.remove();
      }
    }
  }

  /**
   * Whether a failed result is a message of Claude Code itself: the text starts with {@code
   * marker}. Output that merely quotes the text, such as {@code cat} of this file, is not one.
   */
  public static boolean isMarked(ToolResultBlock r, String text, String marker) {
    return r.isError() && text.stripLeading().startsWith(marker);
  }

  /**
   * The outcome of a call from its result: interruption or rejection first, then {@code is_error}.
   */
  static ToolCall.Status statusOf(ToolResultBlock r) {
    String text = textOf(r.content());
    if (isMarked(r, text, INTERRUPTED_TEXT) || isMarked(r, text, REJECTED_TEXT)) {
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
