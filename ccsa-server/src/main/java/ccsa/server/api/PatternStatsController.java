package ccsa.server.api;

import ccsa.store.Database;
import ccsa.store.PatternStatsQuery;
import ccsa.store.grid.GridRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Pattern statistics (E17): grouped rows and the time series of one pattern. */
@RestController
@RequestMapping("/api/v1/stats/patterns")
@Tag(name = "pattern-stats")
public class PatternStatsController {

  private final Database db;
  private final PatternService patterns;

  public PatternStatsController(Database db, PatternService patterns) {
    this.db = db;
    this.patterns = patterns;
  }

  @PostMapping("/query")
  @Operation(
      operationId = "queryPatternStats",
      summary = "Pattern statistics, one row per combination of the groupBy values",
      description =
          "groupBy: pattern, group, tool, project, session, model, agent, day, week (default"
              + " pattern). The body is a grid request; it may filter on those columns, on ts and on"
              + " the metrics. attributedTokensEstimate is an ESTIMATE: the output tokens of the"
              + " assistant message carrying a call, split evenly over its tool calls. daily holds"
              + " the calls per day of the 30 days that end on the day of the latest stored call.")
  public PatternStatsQuery.Page query(
      @RequestParam(name = "groupBy", required = false) List<String> groupBy,
      @RequestBody(required = false) GridRequest request) {
    List<String> keys = groupBy;
    if (keys == null && request != null) {
      keys = request.groupBy();
    }
    return PatternStatsQuery.query(
        db, keys == null || keys.isEmpty() ? List.of("pattern") : keys, request);
  }

  @GetMapping("/{id}/series")
  @Operation(
      operationId = "getPatternSeries",
      summary = "Calls, errors, error rate and latency p50/p95 per day or week")
  public List<Map<String, Object>> series(
      @PathVariable("id") long id,
      @RequestParam(name = "bucket", defaultValue = "day") String bucket) {
    patterns.get(id);
    return PatternStatsQuery.series(db, id, bucket);
  }
}
