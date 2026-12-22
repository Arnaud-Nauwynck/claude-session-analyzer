package ccsa.store;

import ccsa.core.session.PredecessorResolver;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@link PredecessorResolver} backed by the ccsa H2 database: maps an entry uuid to the session
 * that owns it, using the rows already ingested. It is how a resumed session finds a predecessor
 * whose file is not among the files given to the assembler.
 *
 * <p>The session being assembled is excluded from the lookup, so an entry of its own never names it
 * as its predecessor. Results are memoized per instance, so one instance should cover one assembly
 * run. Not thread-safe.
 */
public final class DbPredecessorResolver implements PredecessorResolver {

  /** Tables searched for the owner of an entry uuid, in this order. */
  static final List<String> UUID_OWNER_TABLES =
      List.of("prompt", "assistant_turn", "tool_call", "error_event");

  private final Database db;
  private final String currentSessionId;
  private final Map<String, String> memo = new HashMap<>();

  /**
   * @param db the database holding the ingested rows
   * @param currentSessionId the session being assembled, excluded from the lookup
   */
  public DbPredecessorResolver(Database db, String currentSessionId) {
    this.db = db;
    this.currentSessionId = currentSessionId;
  }

  @Override
  public String sessionIdOf(String uuid) {
    if (uuid == null) {
      return null;
    }
    if (!memo.containsKey(uuid)) {
      memo.put(uuid, ownerOf(uuid));
    }
    return memo.get(uuid);
  }

  /** The session owning an entry uuid in the database (other than the current one), or null. */
  private String ownerOf(String uuid) {
    try (Connection c = db.dataSource().getConnection()) {
      for (String table : UUID_OWNER_TABLES) {
        try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT session_id FROM "
                    + table
                    + " WHERE entry_uuid = ? AND session_id <> ? FETCH FIRST 1 ROWS ONLY")) {
          ps.setString(1, uuid);
          ps.setString(2, currentSessionId);
          try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
              return rs.getString(1);
            }
          }
        }
      }
      return null;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot resolve predecessor of " + uuid, e);
    }
  }
}
