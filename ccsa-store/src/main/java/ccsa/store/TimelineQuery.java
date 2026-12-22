package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The stored timeline of one session: user prompts and tool calls, in time order. Values are raw;
 * redaction is applied by the caller at the API boundary.
 */
public final class TimelineQuery {

  private TimelineQuery() {}

  /**
   * One timeline entry.
   *
   * @param kind {@code prompt} or {@code tool_call}
   * @param ts the entry timestamp, may be null
   * @param agentId the agent that produced it, null for the main chain
   * @param entryUuid the source entry uuid, may be null
   * @param toolUseId the tool use id, null for prompts
   * @param tool the tool name, null for prompts
   * @param text the prompt text, null for tool calls
   * @param input the tool input JSON text, null for prompts
   * @param errorHead the start of the error text, null when there is none
   */
  public record TimelineRow(
      String kind,
      Instant ts,
      String agentId,
      String entryUuid,
      String toolUseId,
      String tool,
      String text,
      String input,
      String errorHead) {}

  /** Whether a session with this id is indexed. */
  public static boolean sessionExists(Database db, String sessionId) throws SQLException {
    Objects.requireNonNull(db, "db");
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement("SELECT 1 FROM session WHERE session_id = ?")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    }
  }

  /**
   * The prompts and tool calls of a session, oldest first; rows without a timestamp come last. The
   * order is stable: ties break on kind, then the database id.
   */
  public static List<TimelineRow> entries(Database db, String sessionId) throws SQLException {
    Objects.requireNonNull(db, "db");
    String sql =
        """
        SELECT kind, ts, agent_id, entry_uuid, tool_use_id, tool, text, input, error_head
          FROM (
            SELECT 'prompt' AS kind, ts, agent_id, entry_uuid, NULL AS tool_use_id, NULL AS tool,
                   text, NULL AS input, NULL AS error_head, id
              FROM prompt WHERE session_id = ?
            UNION ALL
            SELECT 'tool_call', ts, agent_id, entry_uuid, tool_use_id, tool,
                   NULL, CAST(input AS VARCHAR), error_head, id
              FROM tool_call WHERE session_id = ?
          ) AS timeline
         ORDER BY ts IS NULL, ts, kind, id
        """;
    List<TimelineRow> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, sessionId);
      ps.setString(2, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(
              new TimelineRow(
                  rs.getString("kind"),
                  instant(rs.getObject("ts", OffsetDateTime.class)),
                  rs.getString("agent_id"),
                  rs.getString("entry_uuid"),
                  rs.getString("tool_use_id"),
                  rs.getString("tool"),
                  rs.getString("text"),
                  rs.getString("input"),
                  rs.getString("error_head")));
        }
      }
    }
    return out;
  }

  private static Instant instant(OffsetDateTime t) {
    return t == null ? null : t.toInstant();
  }
}
