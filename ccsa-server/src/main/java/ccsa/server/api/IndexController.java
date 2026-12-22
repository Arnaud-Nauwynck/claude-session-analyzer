package ccsa.server.api;

import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Index status: how many sessions are indexed and what secret redaction has masked so far. */
@RestController
@RequestMapping("/api/v1/index")
@Tag(name = "index")
public class IndexController {

  /**
   * Redaction statistics.
   *
   * @param enabled whether secrets are masked on display and export
   * @param totalMatches matches replaced across all rules since the server started
   * @param matchesPerRule matches replaced per active rule since the server started, built-in rules
   *     first; empty when redaction is disabled
   */
  public record RedactionStats(
      boolean enabled, long totalMatches, Map<String, Long> matchesPerRule) {}

  /**
   * The index status.
   *
   * @param sessionCount the number of indexed sessions
   * @param redaction the redaction statistics (in memory, reset on restart)
   */
  public record IndexStatus(long sessionCount, RedactionStats redaction) {}

  private final Database db;
  private final RedactionService redaction;

  public IndexController(Database db, RedactionService redaction) {
    this.db = db;
    this.redaction = redaction;
  }

  @GetMapping("/status")
  @Operation(
      operationId = "getIndexStatus",
      summary = "Indexed session count and redaction match counts per rule")
  public IndexStatus status() {
    return new IndexStatus(
        sessionCount(),
        new RedactionStats(redaction.enabled(), redaction.totalMatches(), redaction.matchCounts()));
  }

  private long sessionCount() {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM session");
        ResultSet rs = ps.executeQuery()) {
      return rs.next() ? rs.getLong(1) : 0L;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot count sessions", e);
    }
  }
}
