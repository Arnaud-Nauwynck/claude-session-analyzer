package ccsa.server.api;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.TextBlock;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.text.Csv;
import ccsa.server.api.SessionController.TimelineItem;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.TimelineQuery;
import ccsa.store.TimelineQuery.TimelineRow;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** The timeline of a session: stored prompts and calls, and the assistant text of its files. */
@Service
class TimelineService {

  private static final Logger LOG = LoggerFactory.getLogger(TimelineService.class);

  private static final List<String> CSV_COLUMNS =
      List.of(
          "kind",
          "ts",
          "session_id",
          "agent_id",
          "entry_uuid",
          "tool_use_id",
          "tool",
          "text",
          "input",
          "error_head");

  private final Database db;
  private final TranscriptService transcripts;
  private final RedactionService redaction;

  TimelineService(Database db, TranscriptService transcripts, RedactionService redaction) {
    this.db = db;
    this.transcripts = transcripts;
    this.redaction = redaction;
  }

  /**
   * The rows of the timeline: with {@code conversation}, those of one agent (null: the main one)
   * with its assistant text; else all of them, or those of {@code agentId} when given.
   *
   * @throws ResponseStatusException 404 for an unknown session
   */
  List<TimelineRow> rows(String sessionId, boolean conversation, String agentId) {
    if (conversation) {
      return conversation(sessionId, agentId);
    }
    return agentId == null ? rows(sessionId) : rowsOfAgent(sessionId, agentId);
  }

  /** One row with its text fields redacted. */
  TimelineItem item(TimelineRow row) {
    return new TimelineItem(
        row.kind(),
        row.ts(),
        row.agentId(),
        row.entryUuid(),
        row.toolUseId(),
        row.tool(),
        redaction.apply(row.text()),
        redaction.apply(row.input()),
        redaction.apply(row.errorHead()));
  }

  /** The whole timeline as CSV. */
  String csv(String sessionId) {
    StringBuilder sb = new StringBuilder();
    sb.append(String.join(",", CSV_COLUMNS)).append('\n');
    for (TimelineRow row : rows(sessionId)) {
      TimelineItem item = item(row);
      String[] cells = {
        item.kind(),
        item.ts() == null ? null : item.ts().toString(),
        sessionId,
        item.agentId(),
        item.entryUuid(),
        item.toolUseId(),
        item.tool(),
        item.text(),
        item.input(),
        item.errorHead()
      };
      for (int i = 0; i < cells.length; i++) {
        sb.append(i == 0 ? "" : ",").append(cells[i] == null ? "" : Csv.cell(cells[i]));
      }
      sb.append('\n');
    }
    return sb.toString();
  }

  private List<TimelineRow> rows(String id) {
    try {
      if (!TimelineQuery.sessionExists(db, id)) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no session " + id);
      }
      return TimelineQuery.entries(db, id);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the timeline of session " + id, e);
    }
  }

  private List<TimelineRow> rowsOfAgent(String id, String agentId) {
    return rows(id).stream().filter(r -> Objects.equals(r.agentId(), agentId)).toList();
  }

  private List<TimelineRow> conversation(String id, String agentId) {
    List<TimelineRow> out = new ArrayList<>(rowsOfAgent(id, agentId));
    out.addAll(assistantText(id, agentId));
    // Stable: rows of one kind keep their stored order.
    out.sort(
        Comparator.comparing(
                TimelineRow::ts, Comparator.nullsLast(Comparator.<Instant>naturalOrder()))
            .thenComparingInt(r -> kindRank(r.kind())));
    return out;
  }

  private static int kindRank(String kind) {
    return switch (kind) {
      case "prompt" -> 0;
      case "assistant_text" -> 1;
      default -> 2;
    };
  }

  /** A session whose files are gone has no assistant text. */
  private List<TimelineRow> assistantText(String id, String agentId) {
    Optional<Session> session;
    try {
      session = transcripts.session(id);
    } catch (IOException e) {
      LOG.warn("cannot read the assistant text of session {}: {}", id, e.getMessage());
      return List.of();
    }
    List<TimelineRow> out = new ArrayList<>();
    for (SessionEntry se : session.map(Session::entries).orElse(List.of())) {
      if (!Objects.equals(se.agentId(), agentId) || !(se.entry() instanceof AssistantEntry a)) {
        continue;
      }
      String text =
          a.message().content().stream()
              .filter(TextBlock.class::isInstance)
              .map(b -> ((TextBlock) b).text())
              .collect(Collectors.joining("\n\n"));
      if (!text.isBlank()) {
        out.add(
            new TimelineRow(
                "assistant_text", a.timestamp(), agentId, a.uuid(), null, null, text, null, null));
      }
    }
    return out;
  }
}
