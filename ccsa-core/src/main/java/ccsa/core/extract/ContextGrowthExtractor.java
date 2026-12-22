package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.SystemEntry;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCalls;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * E13: one {@link ContextGrowthRow} per assistant turn that has a {@code message.id}, main agent
 * and subagents alike, in turn order (the same turns as E02). The context tokens are input + cache
 * read + cache creation. The delta is taken against the previous turn of the same agent, and a
 * compact boundary seen since that previous turn is flagged on the turn that follows it.
 */
public final class ContextGrowthExtractor implements Extractor<ContextGrowthRow> {

  public static final String ID = "E13";

  /** The {@code subtype} of a system entry that marks a compaction. */
  static final String COMPACT_BOUNDARY = "compact_boundary";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<ContextGrowthRow> rowType() {
    return ContextGrowthRow.class;
  }

  @Override
  public Stream<ContextGrowthRow> extract(Session s, ExtractContext ctx) {
    List<AssistantTurn> turns =
        AssistantTurns.group(s, ToolCalls.pair(s)).stream()
            .filter(t -> t.messageId() != null)
            .toList();

    // The turn whose first entry is a given entry, so the entry walk can find the turn starts.
    Map<SessionEntry, AssistantTurn> turnByFirstEntry = new IdentityHashMap<>();
    for (AssistantTurn t : turns) {
      turnByFirstEntry.put(t.entries().get(0), t);
    }

    Map<String, Long> previous = new HashMap<>();
    Map<String, Boolean> pendingCompaction = new HashMap<>();
    List<ContextGrowthRow> out = new ArrayList<>();
    for (SessionEntry se : s.entries()) {
      String agentKey = Objects.toString(se.agentId(), "");
      if (se.entry() instanceof SystemEntry sys && COMPACT_BOUNDARY.equals(sys.subtype())) {
        pendingCompaction.put(agentKey, true);
        continue;
      }
      AssistantTurn t = turnByFirstEntry.get(se);
      if (t == null || !(se.entry() instanceof AssistantEntry)) {
        continue;
      }
      long context = t.contextTokens();
      Long prev = previous.put(agentKey, context);
      boolean compaction = pendingCompaction.getOrDefault(agentKey, false);
      pendingCompaction.put(agentKey, false);
      out.add(
          new ContextGrowthRow(
              s.id(),
              t.agentId(),
              t.entries().get(0).entry().uuid(),
              t.index(),
              t.firstTimestamp(),
              t.messageId(),
              context,
              prev == null ? null : context - prev,
              compaction));
    }
    return out.stream();
  }
}
