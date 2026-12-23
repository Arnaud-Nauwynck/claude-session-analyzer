package ccsa.core.extract;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.TextBlock;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import java.util.ArrayList;
import java.util.List;

/**
 * The assistant text of a session, one {@link AssistantTextRow} per assistant turn that has text,
 * main agent and subagents alike. It feeds the full-text search and is not an extract grid, so it
 * is not an {@link Extractor}.
 */
public final class AssistantTexts {

  private AssistantTexts() {}

  /** The rows of a session, in turn order. */
  public static List<AssistantTextRow> of(Session session) {
    List<AssistantTextRow> rows = new ArrayList<>();
    for (AssistantTurn turn : AssistantTurns.group(session, List.of())) {
      SessionEntry first = null;
      List<String> texts = new ArrayList<>();
      for (SessionEntry se : turn.entries()) {
        for (ContentBlock block : ((AssistantEntry) se.entry()).message().content()) {
          if (block instanceof TextBlock t && t.text() != null && !t.text().isBlank()) {
            first = first == null ? se : first;
            texts.add(t.text());
          }
        }
      }
      if (first != null) {
        rows.add(
            new AssistantTextRow(
                session.id(),
                turn.agentId(),
                first.entry().uuid(),
                first.entry().timestamp(),
                String.join("\n", texts)));
      }
    }
    return rows;
  }
}
