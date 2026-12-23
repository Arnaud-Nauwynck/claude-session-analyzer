package ccsa.server.api;

import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.SearchQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** E16: full-text search over prompts, assistant text and Bash commands. */
@RestController
@RequestMapping("/api/v1/search")
@Tag(name = "search")
public class SearchController {

  private static final int PAGE = 100;
  private static final int MAX_PAGE = 1000;

  /**
   * One hit.
   *
   * @param kind {@code PROMPT}, {@code ASSISTANT} or {@code COMMAND}
   * @param sessionId the session id
   * @param agentId the subagent id, or null for the main agent
   * @param entryUuid the entry that holds the match
   * @param toolUseId the tool call of a command, else null
   * @param project the encoded project directory
   * @param ts the timestamp, may be null
   * @param snippet HTML-escaped excerpt with the matching words in {@code <mark>}
   */
  public record SearchHit(
      SearchQuery.Kind kind,
      String sessionId,
      String agentId,
      String entryUuid,
      String toolUseId,
      String project,
      Instant ts,
      String snippet) {}

  /**
   * One page of hits, newest first.
   *
   * @param rows the hits
   * @param lastRow the total number of hits when this page reaches the end, else -1
   */
  public record SearchPage(List<SearchHit> rows, long lastRow) {}

  private final SearchQuery search;
  private final RedactionService redaction;

  public SearchController(Database db, RedactionService redaction) {
    this.search = new SearchQuery(db);
    this.redaction = redaction;
  }

  @GetMapping
  @Operation(
      operationId = "search",
      summary =
          "Prompts, assistant text and Bash commands holding every word of q, newest first, rows"
              + " startRow (inclusive) to endRow (exclusive)")
  public ResponseEntity<SearchPage> search(
      @RequestParam(name = "q") String q,
      @RequestParam(name = "startRow", defaultValue = "0") long startRow,
      @RequestParam(name = "endRow", required = false) Long endRow,
      @RequestParam(name = "project", required = false) String project,
      @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate from,
      @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate to) {
    long end = endRow == null ? startRow + PAGE : endRow;
    if (startRow < 0 || end <= startRow || end - startRow > MAX_PAGE) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "need 0 <= startRow < endRow <= startRow + " + MAX_PAGE);
    }
    SearchQuery.Page page =
        search.search(
            new SearchQuery.Request(q, project, from, to, startRow, (int) (end - startRow)));
    List<SearchHit> rows =
        page.hits().stream()
            .map(
                h ->
                    new SearchHit(
                        h.kind(),
                        h.sessionId(),
                        h.agentId(),
                        h.entryUuid(),
                        h.toolUseId(),
                        h.project(),
                        h.ts(),
                        // Masked before the excerpt is cut, so no part of a secret slips through.
                        SearchSnippet.of(redaction.apply(h.text()), q)))
            .toList();
    return ResponseEntity.ok()
        .header(SessionController.REDACTION_HEADER, redaction.enabled() ? "enabled" : "disabled")
        .body(new SearchPage(rows, page.lastRow()));
  }
}
