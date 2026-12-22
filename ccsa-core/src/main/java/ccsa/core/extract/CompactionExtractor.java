package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.SystemEntry;
import ccsa.core.model.TextBlock;
import ccsa.core.model.UserEntry;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * E12: one {@link CompactionRow} per {@code compact_boundary} system entry, main agent and
 * subagents alike, in entry order. The summary text is taken from the next {@code isCompactSummary}
 * user entry of the same agent. {@code postTokens} is the context size of the next assistant turn
 * of the same agent (the same turns as E02 and E13).
 */
public final class CompactionExtractor implements Extractor<CompactionRow> {

  public static final String ID = "E12";

  /** The {@code subtype} of a system entry that marks a compaction. */
  static final String COMPACT_BOUNDARY = "compact_boundary";

  /** A boundary whose following turn and summary are still being looked for. */
  private static final class Pending {
    final SessionEntry boundary;
    final String trigger;
    final Long preTokens;
    Long postTokens;
    String summaryText;

    Pending(SessionEntry boundary, String trigger, Long preTokens) {
      this.boundary = boundary;
      this.trigger = trigger;
      this.preTokens = preTokens;
    }
  }

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<CompactionRow> rowType() {
    return CompactionRow.class;
  }

  @Override
  public Stream<CompactionRow> extract(Session s, ExtractContext ctx) {
    List<AssistantTurn> turns =
        AssistantTurns.group(s, ToolCalls.pair(s)).stream()
            .filter(t -> t.messageId() != null)
            .toList();

    Map<SessionEntry, AssistantTurn> turnByFirstEntry = new IdentityHashMap<>();
    for (AssistantTurn t : turns) {
      turnByFirstEntry.put(t.entries().get(0), t);
    }

    List<Pending> found = new ArrayList<>();
    Map<String, Pending> openByAgent = new HashMap<>();
    for (SessionEntry se : s.entries()) {
      String agentKey = Objects.toString(se.agentId(), "");
      if (se.entry() instanceof SystemEntry sys && COMPACT_BOUNDARY.equals(sys.subtype())) {
        Pending p =
            new Pending(se, text(sys.compactMetadata(), "trigger"), number(sys.compactMetadata()));
        found.add(p);
        openByAgent.put(agentKey, p);
        continue;
      }
      Pending open = openByAgent.get(agentKey);
      if (open == null) {
        continue;
      }
      if (se.entry() instanceof UserEntry u
          && u.raw().path("isCompactSummary").asBoolean(false)
          && open.summaryText == null) {
        open.summaryText = textOf(u);
        continue;
      }
      AssistantTurn t = turnByFirstEntry.get(se);
      if (t != null && se.entry() instanceof AssistantEntry) {
        open.postTokens = t.contextTokens();
        openByAgent.remove(agentKey);
      }
    }

    List<CompactionRow> out = new ArrayList<>(found.size());
    for (Pending p : found) {
      out.add(
          new CompactionRow(
              s.id(),
              p.boundary.agentId(),
              p.boundary.entry().uuid(),
              p.boundary.entry().timestamp(),
              p.trigger,
              p.preTokens,
              p.postTokens,
              p.summaryText));
    }
    return out.stream();
  }

  private static String textOf(UserEntry u) {
    StringBuilder sb = new StringBuilder();
    boolean any = false;
    for (ContentBlock b : u.message().content()) {
      if (b instanceof TextBlock t && t.text() != null) {
        sb.append(t.text());
        any = true;
      }
    }
    return any ? sb.toString() : null;
  }

  private static String text(JsonNode meta, String field) {
    return meta == null || !meta.hasNonNull(field) ? null : meta.get(field).asText();
  }

  private static Long number(JsonNode meta) {
    return meta == null || !meta.hasNonNull("preTokens") ? null : meta.get("preTokens").asLong();
  }
}
