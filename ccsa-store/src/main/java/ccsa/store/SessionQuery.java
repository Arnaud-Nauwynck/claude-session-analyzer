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

/** Read queries over the indexed sessions. */
public final class SessionQuery {

  private SessionQuery() {}

  /**
   * One indexed session.
   *
   * @param id the session id
   * @param project the encoded project directory name
   * @param start the first entry timestamp, may be null
   * @param end the last entry timestamp, may be null
   * @param turns the number of assistant turns
   * @param title the session title, may be null
   */
  public record SessionRow(
      String id, String project, Instant start, Instant end, int turns, String title) {}

  /**
   * The indexed sessions, newest first.
   *
   * @param db the database
   * @param project the encoded project directory to keep, or null for all projects
   * @param since keep sessions that started at or after this instant, or null for all
   */
  public static List<SessionRow> list(Database db, String project, Instant since)
      throws SQLException {
    Objects.requireNonNull(db, "db");
    StringBuilder sql =
        new StringBuilder(
            "SELECT session_id, project, start, \"end\", turns, title FROM session WHERE 1 = 1");
    if (project != null) {
      sql.append(" AND project = ?");
    }
    if (since != null) {
      sql.append(" AND start >= ?");
    }
    sql.append(" ORDER BY start DESC, session_id");
    List<SessionRow> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql.toString())) {
      int i = 1;
      if (project != null) {
        ps.setString(i++, project);
      }
      if (since != null) {
        ps.setObject(i, OffsetDateTime.ofInstant(since, java.time.ZoneOffset.UTC));
      }
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(
              new SessionRow(
                  rs.getString(1),
                  rs.getString(2),
                  instant(rs.getObject(3, OffsetDateTime.class)),
                  instant(rs.getObject(4, OffsetDateTime.class)),
                  rs.getInt(5),
                  rs.getString(6)));
        }
      }
    }
    return out;
  }

  private static Instant instant(OffsetDateTime t) {
    return t == null ? null : t.toInstant();
  }
}
