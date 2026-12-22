package ccsa.store;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * What surrounds one stored tool call: the user prompt that triggered it, the assistant text of the
 * same turn, its input and its result. The assistant text and the result are not stored, so they
 * are read on demand from the session file or its archive copy.
 *
 * @param prompt the text of the triggering prompt, or null
 * @param assistantText the text blocks of the assistant message holding the call, or null when it
 *     has none or its file can no longer be read
 * @param result the whole result text, or null when there is none or it can no longer be read
 */
public record CallContext(
    String sessionId,
    String toolUseId,
    String agentId,
    String entryUuid,
    String tool,
    OffsetDateTime ts,
    String status,
    String input,
    String promptUuid,
    OffsetDateTime promptTs,
    String prompt,
    String assistantText,
    String result) {

  /**
   * Reads the context of a call that targeted a path or a path below it.
   *
   * @param sessionId the session of the call, or null: a resumed session can repeat the calls of
   *     its predecessor, and the first one indexed is then taken
   * @return empty when no such call targeted the path
   */
  public static Optional<CallContext> read(
      Database db, long pathId, String toolUseId, String sessionId) {
    String sql =
        "SELECT t.session_id, t.agent_id, t.entry_uuid, t.tool, t.ts, t.status, t.input,"
            + " t.prompt_uuid, t.assistant_message_id, t.result_file, t.result_byte_offset,"
            + " t.result_byte_length FROM tool_call t WHERE t.tool_use_id = ?"
            + (sessionId == null ? "" : " AND t.session_id = ?")
            + " AND EXISTS (SELECT 1 FROM file_event fe JOIN path_closure pc"
            + " ON pc.descendant_id = fe.path_id WHERE pc.ancestor_id = ?"
            + " AND fe.session_id = t.session_id AND fe.tool_use_id = t.tool_use_id)"
            + " ORDER BY t.id LIMIT 1";
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      int i = 1;
      ps.setString(i++, toolUseId);
      if (sessionId != null) {
        ps.setString(i++, sessionId);
      }
      ps.setLong(i, pathId);
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        String session = rs.getString(1);
        String agentId = rs.getString(2);
        String input = rs.getString(7);
        String promptUuid = rs.getString(8);
        OffsetDateTime ts = rs.getObject(5, OffsetDateTime.class);
        ToolCall call =
            FileRuleRematch.call(
                toolUseId, rs.getString(4), null, null, agentId, rs.getString(3), null);
        Map<String, FileRuleRematch.Source> sources = FileRuleRematch.sourcesOf(c, session);
        ToolResultBlock result =
            FileRuleRematch.readResult(
                new FileRuleRematch.Affected(call, rs.getString(10), rs.getLong(11), rs.getInt(12)),
                sources.get(rs.getString(10)));
        String messageId = rs.getString(9);
        String text =
            messageId == null
                ? null
                : assistantText(sourcesOfAgent(c, session, agentId), messageId);
        Prompt prompt = promptUuid == null ? null : prompt(c, session, promptUuid);
        return Optional.of(
            new CallContext(
                session,
                toolUseId,
                agentId,
                call.entryUuid(),
                call.name(),
                ts,
                rs.getString(6),
                input,
                promptUuid,
                prompt == null ? null : prompt.ts(),
                prompt == null ? null : prompt.text(),
                text,
                result == null ? null : textOf(result.content())));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the context of call " + toolUseId, e);
    }
  }

  private record Prompt(OffsetDateTime ts, String text) {}

  private static Prompt prompt(Connection c, String sessionId, String uuid) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("SELECT ts, text FROM prompt WHERE session_id = ? AND entry_uuid = ?")) {
      ps.setString(1, sessionId);
      ps.setString(2, uuid);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next()
            ? new Prompt(rs.getObject(1, OffsetDateTime.class), rs.getString(2))
            : null;
      }
    }
  }

  /** The files holding the entries of one agent; the main agent has no id. */
  private static List<FileRuleRematch.Source> sourcesOfAgent(
      Connection c, String sessionId, String agentId) throws SQLException {
    List<FileRuleRematch.Source> out = new ArrayList<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT path, head_hash, archived_path FROM session_file WHERE session_id = ?"
                + " AND agent_id IS NOT DISTINCT FROM ? ORDER BY path")) {
      ps.setString(1, sessionId);
      ps.setString(2, agentId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          String archived = rs.getString(3);
          out.add(
              new FileRuleRematch.Source(
                  Path.of(rs.getString(1)),
                  rs.getString(2),
                  archived == null ? null : Path.of(archived)));
        }
      }
    }
    return out;
  }

  /**
   * The text of an assistant message. Claude Code writes one entry per content block, so the text
   * and the call are in different entries with the same message id.
   */
  private static String assistantText(List<FileRuleRematch.Source> sources, String messageId) {
    List<String> texts = new ArrayList<>();
    Consumer<ccsa.core.model.Entry> sink =
        entry -> {
          if (entry instanceof AssistantEntry a
              && a.message() != null
              && messageId.equals(a.message().id())) {
            for (ContentBlock b : a.message().content()) {
              if (b instanceof TextBlock t && t.text() != null && !t.text().isBlank()) {
                texts.add(t.text());
              }
            }
          }
        };
    for (FileRuleRematch.Source s : sources) {
      try {
        if (Files.isRegularFile(s.path())) {
          SessionFileParser.parse(s.path(), sink);
        } else if (s.archived() != null) {
          try (InputStream in = Archive.open(s.archived())) {
            SessionFileParser.parse(s.path(), in, sink);
          }
        }
      } catch (IOException e) {
        // The file vanished: the context is shown without its text.
      }
    }
    return texts.isEmpty() ? null : String.join("\n\n", texts);
  }

  /** The text of a tool result: a string, or the text blocks of an array. */
  private static String textOf(JsonNode content) {
    if (content == null || content.isNull()) {
      return null;
    }
    if (content.isTextual()) {
      return content.asText();
    }
    List<String> parts = new ArrayList<>();
    for (JsonNode block : content) {
      if (block.path("text").isTextual()) {
        parts.add(block.get("text").asText());
      }
    }
    return String.join("\n", parts);
  }
}
