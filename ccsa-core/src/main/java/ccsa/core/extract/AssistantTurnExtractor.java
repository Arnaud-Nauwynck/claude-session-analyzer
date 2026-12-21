package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.TokenUsage;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCalls;
import java.util.List;
import java.util.stream.Stream;

/**
 * E02: one {@link AssistantTurnRow} per assistant turn that has a {@code message.id}, main agent
 * and subagents alike, in turn order. Turns without a message id are skipped, as in E01, so the
 * token totals over the rows equal the deduplicated totals of E01. Token counts only; no cost.
 */
public final class AssistantTurnExtractor implements Extractor<AssistantTurnRow> {

  public static final String ID = "E02";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<AssistantTurnRow> rowType() {
    return AssistantTurnRow.class;
  }

  @Override
  public Stream<AssistantTurnRow> extract(Session s, ExtractContext ctx) {
    List<AssistantTurn> turns = AssistantTurns.group(s, ToolCalls.pair(s));
    return turns.stream()
        .filter(t -> t.messageId() != null)
        .map(t -> row(s, t));
  }

  private static AssistantTurnRow row(Session s, AssistantTurn t) {
    TokenUsage u = t.usage();
    return new AssistantTurnRow(
        s.id(),
        t.agentId(),
        t.messageId(),
        t.entries().get(0).entry().uuid(),
        t.model(),
        t.index(),
        t.firstTimestamp(),
        u.input(),
        u.output(),
        u.cacheRead(),
        u.cacheCreation(),
        t.contextTokens());
  }
}
