package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * E16: the full-text search over prompts, assistant text and Bash commands, on the native H2
 * full-text index. A query matches the rows holding every one of its words (whole words, any case).
 * The native index does not rank, so hits come newest first. Pages of common words are read with
 * {@link NewestFirstScan} instead, where it can.
 */
public final class SearchQuery {

  /** Where a hit was found, with its table and text column. */
  public enum Kind {
    PROMPT("prompt", "text"),
    ASSISTANT("assistant_text", "text"),
    COMMAND("bash_cmd", "command");

    final String table;
    final String column;

    Kind(String table, String column) {
      this.table = table;
      this.column = column;
    }
  }

  /**
   * One search.
   *
   * @param q the words searched
   * @param project the encoded project directory, or null for all
   * @param from the first UTC day, inclusive, or null
   * @param to the last UTC day, inclusive, or null
   * @param offset the number of hits skipped
   * @param limit the most hits returned
   */
  public record Request(
      String q, String project, LocalDate from, LocalDate to, long offset, int limit) {}

  /** One hit with the whole text that matched. {@code toolUseId} is set for commands only. */
  public record Hit(
      Kind kind,
      String sessionId,
      String agentId,
      String entryUuid,
      String toolUseId,
      String project,
      Instant ts,
      String text) {}

  /**
   * One page of hits.
   *
   * @param hits the hits of the page
   * @param lastRow the total number of hits when this page reaches the end, else -1
   */
  public record Page(List<Hit> hits, long lastRow) {}

  private final Database db;

  private final NewestFirstScan.Limits limits;

  public SearchQuery(Database db) {
    this(db, NewestFirstScan.Limits.DEFAULT);
  }

  SearchQuery(Database db, NewestFirstScan.Limits limits) {
    this.db = db;
    this.limits = limits;
  }

  public Page search(Request request) {
    List<Object> args = new ArrayList<>();
    String sql =
        matches(request, args)
            + " ORDER BY h.ts DESC NULLS LAST, h.session_id, h.entry_uuid, h.kind, h.id"
            + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
    args.add(request.offset());
    // One more than asked, to know whether the page reaches the end.
    args.add(request.limit() + 1);
    try (Connection c = db.dataSource().getConnection()) {
      Optional<NewestFirstScan.Result> scanned =
          NewestFirstScan.page(db.dataSource(), c, request, limits);
      if (scanned.isPresent()) {
        return new Page(hits(c, scanned.get().matches()), scanned.get().lastRow());
      }
      List<Hit> hits = new ArrayList<>();
      boolean more = false;
      try (PreparedStatement ps = prepare(c, sql, args);
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          if (hits.size() == request.limit()) {
            more = true;
            break;
          }
          hits.add(hit(c, rs));
        }
      }
      long lastRow = -1;
      if (!more) {
        // Past the end, the offset says nothing about the total.
        lastRow =
            hits.isEmpty() && request.offset() > 0
                ? count(c, request)
                : request.offset() + hits.size();
      }
      return new Page(hits, lastRow);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot search", e);
    }
  }

  /** The hits of scanned rows, with the project of their session. */
  private static List<Hit> hits(Connection c, List<NewestFirstScan.Match> matches)
      throws SQLException {
    List<Hit> hits = new ArrayList<>();
    try (PreparedStatement ps =
        c.prepareStatement("SELECT project FROM session WHERE session_id = ?")) {
      for (NewestFirstScan.Match m : matches) {
        ps.setString(1, m.sessionId());
        try (ResultSet rs = ps.executeQuery()) {
          hits.add(
              new Hit(
                  m.kind(),
                  m.sessionId(),
                  m.agentId(),
                  m.entryUuid(),
                  m.toolUseId(),
                  rs.next() ? rs.getString(1) : null,
                  m.ts() == null ? null : m.ts().toInstant(),
                  m.text()));
        }
      }
    }
    return hits;
  }

  private static PreparedStatement prepare(Connection c, String sql, List<Object> args)
      throws SQLException {
    PreparedStatement ps = c.prepareStatement(sql);
    for (int i = 0; i < args.size(); i++) {
      ps.setObject(i + 1, args.get(i));
    }
    return ps;
  }

  /** The hits of one kind, without their text, which is read for the page only. */
  private static String branch(Kind kind) {
    return "SELECT '"
        + kind.name()
        + "' AS kind, t.id, t.session_id, t.agent_id, t.entry_uuid, "
        + (kind == Kind.COMMAND ? "t.tool_use_id" : "CAST(NULL AS VARCHAR)")
        + " AS tool_use_id, t.ts FROM FT_SEARCH_DATA(?, 0, 0) f JOIN "
        + kind.table
        + " t ON t.id = CAST(f.KEYS[1] AS BIGINT) WHERE f.\"TABLE\" = '"
        + kind.table.toUpperCase(Locale.ROOT)
        + "'";
  }

  /** All the hits passing the filters; its parameters are appended to {@code args}. */
  private static String matches(Request request, List<Object> args) {
    List<String> branches = new ArrayList<>();
    for (Kind kind : Kind.values()) {
      branches.add(branch(kind));
      args.add(request.q());
    }
    StringBuilder sql =
        new StringBuilder("SELECT h.*, s.project FROM (")
            .append(String.join(" UNION ALL ", branches))
            .append(") h JOIN session s ON s.session_id = h.session_id WHERE TRUE");
    if (request.project() != null) {
      sql.append(" AND s.project = ?");
      args.add(request.project());
    }
    if (request.from() != null) {
      sql.append(" AND h.ts >= ?");
      args.add(request.from().atStartOfDay().atOffset(ZoneOffset.UTC));
    }
    if (request.to() != null) {
      sql.append(" AND h.ts < ?");
      args.add(request.to().plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
    }
    return sql.toString();
  }

  private static long count(Connection c, Request request) throws SQLException {
    List<Object> args = new ArrayList<>();
    String sql = "SELECT COUNT(*) FROM (" + matches(request, args) + ")";
    try (PreparedStatement ps = prepare(c, sql, args);
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static Hit hit(Connection c, ResultSet rs) throws SQLException {
    Kind kind = Kind.valueOf(rs.getString("kind"));
    String text;
    try (PreparedStatement ps =
        c.prepareStatement("SELECT " + kind.column + " FROM " + kind.table + " WHERE id = ?")) {
      ps.setLong(1, rs.getLong("id"));
      try (ResultSet body = ps.executeQuery()) {
        text = body.next() ? body.getString(1) : null;
      }
    }
    OffsetDateTime ts = rs.getObject("ts", OffsetDateTime.class);
    return new Hit(
        kind,
        rs.getString("session_id"),
        rs.getString("agent_id"),
        rs.getString("entry_uuid"),
        rs.getString("tool_use_id"),
        rs.getString("project"),
        ts == null ? null : ts.toInstant(),
        text);
  }
}
