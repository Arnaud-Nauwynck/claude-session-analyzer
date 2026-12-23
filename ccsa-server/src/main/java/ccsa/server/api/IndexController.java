package ccsa.server.api;

import ccsa.server.jobs.Job;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Index status: how many sessions are indexed, what secret redaction has masked so far, the past
 * ingest runs with their drift reports, and the trigger of a re-index.
 */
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

  /** One {@code ingest_run} row; {@code finished} and {@code durationMs} may be null. */
  public record IngestRun(
      long id,
      Instant started,
      Instant finished,
      int files,
      long entries,
      long skippedLines,
      int driftCount,
      Long durationMs) {}

  /** One unrecognised entry type, block type or field. */
  public record DriftFinding(
      String version,
      String kind,
      String name,
      long count,
      String file,
      long line,
      String example,
      boolean acknowledged) {}

  /** The drift findings of the sessions one run read, by version and then finding. */
  public record Drift(long runId, List<DriftFinding> findings) {}

  private static final int MAX_RUNS = 500;

  private final Database db;
  private final RedactionService redaction;
  private final ReindexService reindex;
  private final ObjectMapper mapper;

  public IndexController(
      Database db, RedactionService redaction, ReindexService reindex, ObjectMapper mapper) {
    this.db = db;
    this.redaction = redaction;
    this.reindex = reindex;
    this.mapper = mapper;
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

  @PostMapping("/run")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      operationId = "runIndex",
      summary = "Starts an incremental re-index job, or returns the one already under way")
  public Job run() {
    return reindex.start();
  }

  @GetMapping("/runs")
  @Operation(operationId = "getIngestRuns", summary = "The last ingest runs, newest first")
  public List<IngestRun> runs() {
    String sql =
        "SELECT id, started, finished, files, entries, skipped_lines, drift_count, duration_ms"
            + " FROM ingest_run ORDER BY id DESC LIMIT "
            + MAX_RUNS;
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<IngestRun> out = new ArrayList<>();
      while (rs.next()) {
        out.add(
            new IngestRun(
                rs.getLong("id"),
                instant(rs, "started"),
                instant(rs, "finished"),
                rs.getInt("files"),
                rs.getLong("entries"),
                rs.getLong("skipped_lines"),
                rs.getInt("drift_count"),
                rs.getObject("duration_ms", Long.class)));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the ingest runs", e);
    }
  }

  @GetMapping("/runs/{id}/drift")
  @Operation(
      operationId = "getDriftReport",
      summary = "Unknown entry types, block types and fields found by one ingest run")
  public Drift drift(@PathVariable("id") long id) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT drift_report FROM ingest_run WHERE id = ?")) {
      ps.setLong(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) {
          throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no ingest run " + id);
        }
        return new Drift(id, findings(rs.getString(1)));
      }
    } catch (SQLException | JsonProcessingException e) {
      throw new IllegalStateException("cannot read the drift report of run " + id, e);
    }
  }

  private List<DriftFinding> findings(String stored) throws JsonProcessingException {
    if (stored == null) {
      return List.of();
    }
    JsonNode report = mapper.readTree(stored);
    // The indexer binds the report as a string, which H2 stores as a JSON string value.
    if (report.isTextual()) {
      report = mapper.readTree(report.textValue());
    }
    List<DriftFinding> out = new ArrayList<>();
    for (JsonNode version : report.path("versions")) {
      for (JsonNode f : version.path("findings")) {
        out.add(
            new DriftFinding(
                version.path("version").asText(),
                f.path("kind").asText(),
                f.path("name").asText(),
                f.path("count").asLong(),
                f.path("file").asText(),
                f.path("line").asLong(),
                f.hasNonNull("example") ? f.get("example").asText() : null,
                f.path("acknowledged").asBoolean()));
      }
    }
    return out;
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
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
