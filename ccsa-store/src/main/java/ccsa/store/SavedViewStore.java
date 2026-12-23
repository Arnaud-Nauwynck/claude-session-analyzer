package ccsa.store;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The {@code saved_view} rows: named grid views. The state is an opaque JSON document. At most one
 * view of a grid is its default.
 */
public final class SavedViewStore {

  private SavedViewStore() {}

  /** One stored view; {@code state} is JSON text. */
  public record SavedView(
      long id,
      String gridId,
      String name,
      String state,
      boolean isDefault,
      OffsetDateTime created,
      OffsetDateTime updated) {}

  /** Another view of the same grid already has the name. */
  public static final class DuplicateNameException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    DuplicateNameException(String name) {
      super("a view named '" + name + "' already exists");
    }
  }

  /** The views of a grid, by name. */
  public static List<SavedView> list(Database db, String gridId) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(select() + " WHERE grid_id = ? ORDER BY LOWER(name), name, id")) {
      ps.setString(1, gridId);
      return read(ps);
    } catch (SQLException e) {
      throw new IllegalStateException("could not read the saved views", e);
    }
  }

  /**
   * Inserts a view. A default view takes the place of the grid's previous default.
   *
   * @throws DuplicateNameException when the grid has a view of that name
   */
  public static SavedView insert(
      Database db, String gridId, String name, String state, boolean isDefault) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            checkName(c, gridId, name, -1);
            if (isDefault) {
              clearDefault(c, gridId);
            }
            try (PreparedStatement ps =
                c.prepareStatement(
                    "INSERT INTO saved_view (grid_id, name, state, is_default)"
                        + " VALUES (?, ?, ? FORMAT JSON, ?)",
                    new String[] {"ID"})) {
              ps.setString(1, gridId);
              ps.setString(2, name);
              ps.setString(3, state);
              ps.setBoolean(4, isDefault);
              ps.executeUpdate();
              try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return find(c, keys.getLong(1)).orElseThrow();
              }
            }
          }
        });
  }

  /**
   * Replaces the name, state and default flag of a view; its grid stays.
   *
   * @return the changed view, or empty when there is none with that id
   * @throws DuplicateNameException when another view of the grid has that name
   */
  public static Optional<SavedView> update(
      Database db, long id, String name, String state, boolean isDefault) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            Optional<SavedView> old = find(c, id);
            if (old.isEmpty()) {
              return old;
            }
            String gridId = old.get().gridId();
            checkName(c, gridId, name, id);
            if (isDefault) {
              clearDefault(c, gridId);
            }
            try (PreparedStatement ps =
                c.prepareStatement(
                    "UPDATE saved_view SET name = ?, state = ? FORMAT JSON, is_default = ?,"
                        + " updated = CURRENT_TIMESTAMP WHERE id = ?")) {
              ps.setString(1, name);
              ps.setString(2, state);
              ps.setBoolean(3, isDefault);
              ps.setLong(4, id);
              ps.executeUpdate();
            }
            return find(c, id);
          }
        });
  }

  /** Deletes a view; false when there is none with that id. */
  public static boolean delete(Database db, long id) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps = c.prepareStatement("DELETE FROM saved_view WHERE id = ?")) {
            ps.setLong(1, id);
            return ps.executeUpdate() > 0;
          }
        });
  }

  private static String select() {
    return "SELECT id, grid_id, name, state, is_default, created, updated FROM saved_view";
  }

  private static Optional<SavedView> find(Connection c, long id) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(select() + " WHERE id = ?")) {
      ps.setLong(1, id);
      return read(ps).stream().findFirst();
    }
  }

  private static List<SavedView> read(PreparedStatement ps) throws SQLException {
    try (ResultSet rs = ps.executeQuery()) {
      List<SavedView> views = new ArrayList<>();
      while (rs.next()) {
        views.add(
            new SavedView(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                new String(rs.getBytes(4), StandardCharsets.UTF_8),
                rs.getBoolean(5),
                rs.getObject(6, OffsetDateTime.class),
                rs.getObject(7, OffsetDateTime.class)));
      }
      return views;
    }
  }

  private static void checkName(Connection c, String gridId, String name, long ownId)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("SELECT 1 FROM saved_view WHERE grid_id = ? AND name = ? AND id <> ?")) {
      ps.setString(1, gridId);
      ps.setString(2, name);
      ps.setLong(3, ownId);
      try (ResultSet rs = ps.executeQuery()) {
        if (rs.next()) {
          throw new DuplicateNameException(name);
        }
      }
    }
  }

  private static void clearDefault(Connection c, String gridId) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("UPDATE saved_view SET is_default = FALSE WHERE grid_id = ?")) {
      ps.setString(1, gridId);
      ps.executeUpdate();
    }
  }
}
