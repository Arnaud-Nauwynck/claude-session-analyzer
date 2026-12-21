package ccsa.core.session;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.Entry;
import ccsa.core.model.TokenUsage;
import ccsa.core.model.ToolUseBlock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Groups the assistant entries of a session into {@link AssistantTurn}s. */
public final class AssistantTurns {

  private AssistantTurns() {}

  /**
   * The turns of a session, in tree order of their first entry. Entries of one agent with the same
   * {@code message.id} form one turn; an entry without a message id is a turn of its own.
   *
   * @param session the assembled session
   * @param calls the tool calls of the session, from {@link ToolCalls#pair}
   */
  public static List<AssistantTurn> group(Session session, List<ToolCall> calls) {
    Map<String, ToolCall> callById = new HashMap<>();
    for (ToolCall call : calls) {
      if (call.name() != null) {
        callById.putIfAbsent(call.toolUseId(), call);
      }
    }

    Map<String, List<SessionEntry>> groups = new LinkedHashMap<>();
    int anonymous = 0;
    for (SessionEntry se : session.entries()) {
      if (!(se.entry() instanceof AssistantEntry a)) {
        continue;
      }
      String messageId = a.message().id();
      String key;
      if (messageId != null) {
        key = agentKey(se.agentId()) + messageId;
      } else {
        key = "entry:" + anonymous++ + ":" + a.uuid();
      }
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(se);
    }

    Map<String, Integer> nextIndex = new HashMap<>();
    List<AssistantTurn> out = new ArrayList<>();
    for (List<SessionEntry> group : groups.values()) {
      AssistantEntry first = (AssistantEntry) group.get(0).entry();
      String agentId = group.get(0).agentId();
      int index = nextIndex.merge(agentKey(agentId), 1, Integer::sum) - 1;

      List<ContentBlock> blocks = new ArrayList<>();
      List<ToolCall> turnCalls = new ArrayList<>();
      Instant firstTs = null;
      Instant lastTs = null;
      for (SessionEntry se : group) {
        Entry e = se.entry();
        AssistantEntry a = (AssistantEntry) e;
        blocks.addAll(a.message().content());
        for (ContentBlock b : a.message().content()) {
          if (b instanceof ToolUseBlock use && callById.containsKey(use.id())) {
            turnCalls.add(callById.get(use.id()));
          }
        }
        if (e.timestamp() != null) {
          firstTs = firstTs == null || e.timestamp().isBefore(firstTs) ? e.timestamp() : firstTs;
          lastTs = lastTs == null || e.timestamp().isAfter(lastTs) ? e.timestamp() : lastTs;
        }
      }

      TokenUsage usage = first.message().usage();
      String model = null;
      for (SessionEntry se : group) {
        String m = ((AssistantEntry) se.entry()).message().model();
        if (m != null) {
          model = m;
          break;
        }
      }
      out.add(
          new AssistantTurn(
              first.message().id(),
              agentId,
              index,
              model,
              group,
              blocks,
              usage,
              turnCalls,
              firstTs,
              lastTs));
    }
    return List.copyOf(out);
  }

  private static String agentKey(String agentId) {
    return agentId == null ? "-main-|" : "agent:" + agentId + "|";
  }
}
