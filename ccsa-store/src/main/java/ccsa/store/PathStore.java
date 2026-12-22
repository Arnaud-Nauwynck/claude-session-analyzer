package ccsa.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The E18 path tree of one project: the {@code path} rows of every file and directory seen, their
 * {@code path_closure} rows, and the incremental {@code dir_stat} rollup.
 *
 * <p>Paths are repo-relative: {@code .} is the repo root, {@code src/a/X.java} is a file below it.
 * Paths under the Claude config directory live below the synthetic root {@code (claude)}, paths
 * outside the repo below {@code (external)}; those roots are siblings of the repo root. Missing
 * parent directories are created on insert.
 *
 * <p>An instance is bound to one connection (one ingest transaction) and caches the ids it has
 * resolved, so it must not outlive that transaction.
 */
final class PathStore {

  /** Synthetic root of paths under the Claude config directory. */
  static final String CLAUDE_ROOT = "(claude)";

  /** Synthetic root of paths outside the repo. */
  static final String EXTERNAL_ROOT = "(external)";

  /** The repo root as a repo-relative path. */
  static final String REPO_ROOT = ".";

  /** Ids in one {@code IN (...)} list, to keep statements small. */
  private static final int IN_CHUNK = 500;

  private final Connection c;
  private final long projectId;
  private final Map<String, Long> ids = new HashMap<>();

  PathStore(Connection c, long projectId) {
    this.c = c;
    this.projectId = projectId;
  }

  /**
   * The repo-relative path of a file event: its {@code repo_rel_path}, or {@code (external)} plus
   * the absolute path when that is missing.
   */
  static String relPathOf(String repoRelPath, String absPath) {
    if (repoRelPath != null && !repoRelPath.isBlank()) {
      return repoRelPath;
    }
    return EXTERNAL_ROOT + absPath;
  }

  /**
   * Returns the id of the path row for {@code relPath}, creating it with its missing parents and
   * their closure rows.
   *
   * @param relPath the repo-relative path (see the class comment)
   * @param isDir whether the leaf is a directory; ancestors are always directories
   */
  long pathId(String relPath, boolean isDir) throws SQLException {
    List<String> segments = segments(relPath);
    boolean synthetic =
        !segments.isEmpty()
            && (segments.get(0).equals(CLAUDE_ROOT) || segments.get(0).equals(EXTERNAL_ROOT));
    String rootRel = synthetic ? segments.get(0) : REPO_ROOT;
    // Depth is the number of segments of the path: the repo root has none, a synthetic root one.
    Long parent = find(rootRel, null, synthetic ? 1 : 0, rootRel, true);
    List<String> rest = synthetic ? segments.subList(1, segments.size()) : segments;
    String prefix = synthetic ? rootRel : "";
    for (int i = 0; i < rest.size(); i++) {
      String seg = rest.get(i);
      prefix = prefix.isEmpty() ? seg : prefix + "/" + seg;
      boolean leaf = i == rest.size() - 1;
      int depth = (synthetic ? 1 : 0) + i + 1;
      parent = find(prefix, parent, depth, seg, !leaf || isDir);
    }
    return parent;
  }

  /** Splits a repo-relative path into its segments, without {@code .} and empty ones. */
  static List<String> segments(String relPath) {
    List<String> out = new ArrayList<>();
    for (String s : relPath.replace('\\', '/').split("/")) {
      if (!s.isEmpty() && !s.equals(".")) {
        out.add(s);
      }
    }
    return out;
  }

  /** Returns the id of a path row, creating it if missing. */
  private Long find(String rel, Long parentId, int depth, String name, boolean isDir)
      throws SQLException {
    Long cached = ids.get(rel);
    if (cached != null) {
      return cached;
    }
    try (PreparedStatement ps =
        c.prepareStatement("SELECT id FROM path WHERE project_id = ? AND rel_path = ?")) {
      ps.setLong(1, projectId);
      ps.setString(2, rel);
      try (ResultSet rs = ps.executeQuery()) {
        if (rs.next()) {
          long id = rs.getLong(1);
          ids.put(rel, id);
          return id;
        }
      }
    }
    long id = insertPath(rel, parentId, depth, name, isDir);
    insertClosure(id, parentId);
    ids.put(rel, id);
    return id;
  }

  private long insertPath(String rel, Long parentId, int depth, String name, boolean isDir)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO path (project_id, rel_path, parent_id, name, depth, is_dir)"
                + " VALUES (?, ?, ?, ?, ?, ?)",
            Statement.RETURN_GENERATED_KEYS)) {
      ps.setLong(1, projectId);
      ps.setString(2, rel);
      if (parentId == null) {
        ps.setNull(3, java.sql.Types.BIGINT);
      } else {
        ps.setLong(3, parentId);
      }
      ps.setString(4, name);
      ps.setInt(5, depth);
      ps.setBoolean(6, isDir);
      ps.executeUpdate();
      try (ResultSet keys = ps.getGeneratedKeys()) {
        keys.next();
        return keys.getLong(1);
      }
    }
  }

  /** Closure rows of a new path: itself at distance 0, and its parent's ancestors one further. */
  private void insertClosure(long id, Long parentId) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO path_closure (ancestor_id, descendant_id, distance) VALUES (?, ?, 0)")) {
      ps.setLong(1, id);
      ps.setLong(2, id);
      ps.executeUpdate();
    }
    if (parentId == null) {
      return;
    }
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO path_closure (ancestor_id, descendant_id, distance)"
                + " SELECT ancestor_id, ?, distance + 1 FROM path_closure WHERE descendant_id = ?")) {
      ps.setLong(1, id);
      ps.setLong(2, parentId);
      ps.executeUpdate();
    }
  }

  /** The ids of the ancestors (self included) of the given paths, without duplicates. */
  static Set<Long> ancestorsOf(Connection c, Collection<Long> pathIds) throws SQLException {
    Set<Long> out = new LinkedHashSet<>();
    try (PreparedStatement ps =
        c.prepareStatement("SELECT ancestor_id FROM path_closure WHERE descendant_id = ?")) {
      for (long pathId : pathIds) {
        ps.setLong(1, pathId);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            out.add(rs.getLong(1));
          }
        }
      }
    }
    return out;
  }

  /** The ids of the ancestors of every path a session touched, as recorded so far. */
  static Set<Long> ancestorsOfSession(Connection c, String sessionId) throws SQLException {
    Set<Long> out = new LinkedHashSet<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT DISTINCT pc.ancestor_id FROM file_event fe"
                + " JOIN path_closure pc ON pc.descendant_id = fe.path_id"
                + " WHERE fe.session_id = ?")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(rs.getLong(1));
        }
      }
    }
    return out;
  }

  /**
   * Recomputes {@code dir_stat} and {@code dir_total} for the given ancestors from the file events
   * below them. Rows of other paths are not touched, so the cost follows the affected ancestors
   * only.
   */
  static void refreshDirStats(Connection c, Collection<Long> ancestorIds) throws SQLException {
    List<Long> all = new ArrayList<>(ancestorIds);
    for (int from = 0; from < all.size(); from += IN_CHUNK) {
      List<Long> chunk = all.subList(from, Math.min(all.size(), from + IN_CHUNK));
      recompute(c, chunk);
    }
  }

  /** Recomputes {@code dir_stat} and {@code dir_total} of every path, in one pass. */
  static void refreshAllDirStats(Connection c) throws SQLException {
    recompute(c, List.of());
  }

  /** Recomputes the rollup rows of the given paths, or of all paths when the list is empty. */
  private static void recompute(Connection c, List<Long> ids) throws SQLException {
    String in = ids.isEmpty() ? null : placeholders(ids.size());
    String ofRows = in == null ? "" : " WHERE path_id IN (" + in + ")";
    String ofAncestors = in == null ? "" : " WHERE pc.ancestor_id IN (" + in + ")";
    List<String> statements =
        List.of(
            "DELETE FROM dir_stat" + ofRows,
            "DELETE FROM dir_total" + ofRows,
            "INSERT INTO dir_stat (path_id, kind, events, distinct_files, sessions, lines,"
                + " lines_added, lines_removed, first_ts, last_ts)"
                + " SELECT pc.ancestor_id, fe.kind, COUNT(*), COUNT(DISTINCT fe.path_id),"
                + " COUNT(DISTINCT fe.session_id), COALESCE(SUM(fe.lines), 0),"
                + " COALESCE(SUM(fe.lines_added), 0), COALESCE(SUM(fe.lines_removed), 0),"
                + " MIN(fe.ts), MAX(fe.ts)"
                + " FROM file_event fe JOIN path_closure pc ON pc.descendant_id = fe.path_id"
                + ofAncestors
                + " GROUP BY pc.ancestor_id, fe.kind",
            "INSERT INTO dir_total (path_id, files, sessions)"
                + " SELECT pc.ancestor_id, COUNT(DISTINCT fe.path_id),"
                + " COUNT(DISTINCT fe.session_id)"
                + " FROM file_event fe JOIN path_closure pc ON pc.descendant_id = fe.path_id"
                + ofAncestors
                + " GROUP BY pc.ancestor_id");
    for (String sql : statements) {
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        bindAll(ps, ids);
        ps.executeUpdate();
      }
    }
  }

  private static String placeholders(int n) {
    return "?, ".repeat(n - 1) + "?";
  }

  private static void bindAll(PreparedStatement ps, List<Long> values) throws SQLException {
    for (int i = 0; i < values.size(); i++) {
      ps.setLong(i + 1, values.get(i));
    }
  }
}
