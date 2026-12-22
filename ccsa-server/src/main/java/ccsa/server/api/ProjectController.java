package ccsa.server.api;

import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Projects: the Claude Code project directories with their sessions and token totals. */
@RestController
@RequestMapping("/api/v1/projects")
@Tag(name = "projects")
public class ProjectController {

  /**
   * One project.
   *
   * @param encodedDir the encoded project directory name
   * @param cwd the working directory read from the entries, may be null
   * @param repoRoot the repository root, may be null
   * @param displayName a display name, may be null
   * @param sessionCount the number of indexed sessions
   * @param lastActivity the end of the most recent session, may be null
   * @param inputTokens input tokens summed over the sessions
   * @param outputTokens output tokens summed over the sessions
   * @param cacheReadTokens cache-read tokens summed over the sessions
   * @param cacheCreationTokens cache-creation tokens summed over the sessions
   */
  public record ProjectItem(
      String encodedDir,
      String cwd,
      String repoRoot,
      String displayName,
      long sessionCount,
      Instant lastActivity,
      long inputTokens,
      long outputTokens,
      long cacheReadTokens,
      long cacheCreationTokens) {}

  private final Database db;
  private final RedactionService redaction;

  public ProjectController(Database db, RedactionService redaction) {
    this.db = db;
    this.redaction = redaction;
  }

  @GetMapping
  @Operation(
      operationId = "listProjects",
      summary = "Projects with session count, last activity and token totals, most recent first")
  public ResponseEntity<List<ProjectItem>> list() {
    String sql =
        """
        SELECT s.project, p.cwd, p.repo_root, p.display_name,
               COUNT(*) AS session_count,
               MAX(s."end") AS last_activity,
               COALESCE(SUM(s.input_tokens), 0),
               COALESCE(SUM(s.output_tokens), 0),
               COALESCE(SUM(s.cache_read_tokens), 0),
               COALESCE(SUM(s.cache_creation_tokens), 0)
          FROM session s
          LEFT JOIN project p ON p.encoded_dir = s.project
         WHERE s.project IS NOT NULL
         GROUP BY s.project, p.cwd, p.repo_root, p.display_name
         ORDER BY last_activity DESC NULLS LAST, s.project
        """;
    List<ProjectItem> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        out.add(
            new ProjectItem(
                rs.getString(1),
                redaction.apply(rs.getString(2)),
                redaction.apply(rs.getString(3)),
                redaction.apply(rs.getString(4)),
                rs.getLong(5),
                instant(rs.getObject(6, OffsetDateTime.class)),
                rs.getLong(7),
                rs.getLong(8),
                rs.getLong(9),
                rs.getLong(10)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot list projects", e);
    }
    return ResponseEntity.ok()
        .header(SessionController.REDACTION_HEADER, redaction.enabled() ? "enabled" : "disabled")
        .body(out);
  }

  private static Instant instant(OffsetDateTime t) {
    return t == null ? null : t.toInstant();
  }
}
