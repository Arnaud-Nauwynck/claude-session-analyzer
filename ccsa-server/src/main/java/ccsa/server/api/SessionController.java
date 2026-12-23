package ccsa.server.api;

import ccsa.core.digest.DigestRenderer;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.server.api.ExtractService.RowsPage;
import ccsa.server.api.ExtractService.SessionRows;
import ccsa.server.redact.RedactionService;
import ccsa.server.security.RevealPolicy;
import ccsa.store.Database;
import ccsa.store.TimelineQuery;
import ccsa.store.TimelineQuery.TimelineRow;
import ccsa.store.grid.GridRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Sessions: the session grid, one session's header, timeline, extract rows, raw entries, digest and
 * CSV export. Every text field leaves the server through {@link RedactionService}; the response
 * header {@value RedactionService#HEADER} tells the UI whether it did.
 */
@RestController
@RequestMapping("/api/v1/sessions")
@Tag(name = "sessions")
public class SessionController {

  /** Response header saying that {@code reveal=true} would be honoured for this request. */
  public static final String REVEAL_HEADER = "X-Ccsa-Reveal";

  /** Largest timeline page a client may ask for. */
  public static final int MAX_TIMELINE_PAGE = 1000;

  /** Default timeline page size. */
  public static final int DEFAULT_TIMELINE_PAGE = 500;

  private static final String CURSOR_PREFIX = "o:";

  private final Database db;
  private final RedactionService redaction;
  private final ExtractService extracts;
  private final RevealPolicy revealPolicy;
  private final TranscriptService transcripts;
  private final TimelineService timelines;
  private final DigestService digests;

  SessionController(
      Database db,
      RedactionService redaction,
      ExtractService extracts,
      RevealPolicy revealPolicy,
      TranscriptService transcripts,
      TimelineService timelines,
      DigestService digests) {
    this.db = db;
    this.redaction = redaction;
    this.extracts = extracts;
    this.revealPolicy = revealPolicy;
    this.transcripts = transcripts;
    this.timelines = timelines;
    this.digests = digests;
  }

  /** One timeline entry, with its text fields already redacted. */
  public record TimelineItem(
      String kind,
      Instant ts,
      String agentId,
      String entryUuid,
      String toolUseId,
      String tool,
      String text,
      String input,
      String errorHead) {}

  /**
   * One page of the ordered timeline.
   *
   * @param sessionId the session id
   * @param redacted whether secrets were masked
   * @param items the entries of this page
   * @param nextCursor the opaque cursor of the next page, null on the last page
   */
  public record Timeline(
      String sessionId, boolean redacted, List<TimelineItem> items, String nextCursor) {}

  /**
   * One session: its session summary row and the number of stored rows per extract.
   *
   * @param sessionId the session id
   * @param session the E01 row, as a map keyed by column name
   * @param rowCounts stored rows per extract id
   */
  public record SessionDetail(
      String sessionId, Map<String, Object> session, Map<String, Long> rowCounts) {}

  /** Session grid rows: the E01 session summary, in the AG Grid request format. */
  @PostMapping("/query")
  @Operation(
      operationId = "querySessions",
      summary = "Session grid (E01) in the AG Grid request format")
  public ResponseEntity<RowsPage> query(@RequestBody(required = false) GridRequest request) {
    RowsPage page =
        extracts.query(extracts.entry("E01"), request == null ? GridRequest.EMPTY : request);
    return redaction.mark(ResponseEntity.ok()).body(page);
  }

  @GetMapping("/{id}")
  @Operation(
      operationId = "getSession",
      summary = "Session header and the number of stored rows per extract")
  public ResponseEntity<SessionDetail> get(@PathVariable("id") String id) {
    RowsPage page =
        extracts.query(
            extracts.entry("E01"),
            new GridRequest(0, 1, null, Map.of("sessionId", ExtractService.textEquals(id)), null));
    if (page.rows().isEmpty()) {
      throw notFound("no session " + id);
    }
    SessionDetail detail = new SessionDetail(id, page.rows().get(0), extracts.rowCounts(id));
    return redaction.mark(ResponseEntity.ok()).body(detail);
  }

  @GetMapping("/{id}/timeline")
  @Operation(
      operationId = "getSessionTimeline",
      summary =
          "Prompts and tool calls of a session, in time order, secrets masked, paged by cursor;"
              + " conversation=true keeps one agent only (the main one, or agentId) and adds its"
              + " assistant text")
  public Timeline timeline(
      @PathVariable("id") String id,
      @RequestParam(name = "cursor", required = false) String cursor,
      @RequestParam(name = "limit", defaultValue = "" + DEFAULT_TIMELINE_PAGE) int limit,
      @RequestParam(name = "conversation", defaultValue = "false") boolean conversation,
      @RequestParam(name = "agentId", required = false) String agentId) {
    if (limit < 1 || limit > MAX_TIMELINE_PAGE) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_TIMELINE_PAGE);
    }
    List<TimelineRow> all = timelines.rows(id, conversation, agentId);
    int from = cursor == null ? 0 : decodeCursor(cursor);
    if (from > all.size()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursor is past the timeline");
    }
    int to = Math.min(all.size(), from + limit);
    List<TimelineItem> items = all.subList(from, to).stream().map(timelines::item).toList();
    String next = to < all.size() ? encodeCursor(to) : null;
    return new Timeline(id, redaction.enabled(), items, next);
  }

  @GetMapping(path = "/{id}/timeline/export", produces = "text/csv")
  @Operation(
      operationId = "exportSessionTimeline",
      summary = "CSV export of the session timeline, secrets masked")
  public ResponseEntity<String> export(
      @PathVariable("id") String id,
      @RequestParam(name = "format", defaultValue = "csv") String format) {
    if (!"csv".equals(format)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported format " + format);
    }
    String csv = timelines.csv(id);
    String name = id.replaceAll("[^A-Za-z0-9._-]", "_");
    return redaction
        .mark(ResponseEntity.ok())
        .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"session-" + name + "-timeline.csv\"")
        .body(csv);
  }

  @GetMapping("/{id}/extracts/{extractId}")
  @Operation(
      operationId = "getSessionExtract",
      summary =
          "All rows of one extract for one session, capped at 50,000 (flagged when truncated)")
  public ResponseEntity<SessionRows> extract(
      @PathVariable("id") String id,
      @PathVariable("extractId") String extractId,
      @RequestParam(name = "includeSubagents", defaultValue = "true") boolean includeSubagents) {
    ExtractCatalog.Entry e = extracts.entry(extractId);
    requireSession(id);
    return redaction.mark(ResponseEntity.ok()).body(extracts.sessionRows(e, id, includeSubagents));
  }

  @GetMapping("/{id}/entries/{uuid}")
  @Operation(
      operationId = "getSessionEntry",
      summary =
          "Raw JSON of one entry, read from the JSONL file or its archive, secrets masked unless a"
              + " local request asks to reveal them")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(type = "object")))
  public ResponseEntity<String> entry(
      @PathVariable("id") String id,
      @PathVariable("uuid") String uuid,
      @RequestParam(name = "reveal", defaultValue = "false") boolean reveal,
      HttpServletRequest request) {
    boolean revealable = redaction.enabled() && revealPolicy.allows(request);
    if (reveal && redaction.enabled() && !revealable) {
      throw new ResponseStatusException(
          HttpStatus.FORBIDDEN, "secrets can only be revealed to a request made on this machine");
    }
    if (transcripts.files(id).isEmpty()) {
      throw notFound("no session " + id);
    }
    String raw;
    try {
      raw =
          transcripts.session(id).map(Session::entries).orElse(List.of()).stream()
              .map(SessionEntry::entry)
              .filter(e -> uuid.equals(e.uuid()))
              .findFirst()
              .orElseThrow(() -> notFound("no entry " + uuid + " in session " + id))
              .raw()
              .toString();
    } catch (IOException e) {
      throw new IllegalStateException("cannot read entry " + uuid + " of session " + id, e);
    }
    ResponseEntity.BodyBuilder ok = ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON);
    if (revealable) {
      ok.header(REVEAL_HEADER, "available");
    }
    if (reveal && revealable) {
      return ok.header(RedactionService.HEADER, "revealed")
          .cacheControl(CacheControl.noStore())
          .body(raw);
    }
    return redaction.mark(ok).body(redaction.apply(raw));
  }

  @GetMapping("/{id}/digest")
  @Operation(
      operationId = "getSessionDigest",
      summary = "Fact digest of a session (E14), Markdown or JSON, secrets masked")
  // Only the text type is declared, so that the generated client reads both formats as text.
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(mediaType = "text/markdown", schema = @Schema(type = "string")))
  public ResponseEntity<String> digest(
      @PathVariable("id") String id,
      @RequestParam(name = "format", defaultValue = "md") String format) {
    DigestRenderer.Format f =
        switch (format) {
          case "md" -> DigestRenderer.Format.MD;
          case "json" -> DigestRenderer.Format.JSON;
          default ->
              throw new ResponseStatusException(
                  HttpStatus.BAD_REQUEST, "format must be md or json");
        };
    Optional<String> digest;
    try {
      digest = digests.render(id, f);
    } catch (IOException e) {
      throw new IllegalStateException("cannot read the files of session " + id, e);
    }
    String text = digest.orElseThrow(() -> notFound("no session " + id));
    MediaType type =
        f == DigestRenderer.Format.JSON
            ? MediaType.APPLICATION_JSON
            : MediaType.parseMediaType("text/markdown;charset=UTF-8");
    return redaction.mark(ResponseEntity.ok()).contentType(type).body(redaction.apply(text));
  }

  private void requireSession(String id) {
    try {
      if (!TimelineQuery.sessionExists(db, id)) {
        throw notFound("no session " + id);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session " + id, e);
    }
  }

  private static String encodeCursor(int offset) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString((CURSOR_PREFIX + offset).getBytes(StandardCharsets.UTF_8));
  }

  private static int decodeCursor(String cursor) {
    try {
      String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      if (!text.startsWith(CURSOR_PREFIX)) {
        throw new IllegalArgumentException("prefix");
      }
      int offset = Integer.parseInt(text.substring(CURSOR_PREFIX.length()));
      if (offset < 0) {
        throw new IllegalArgumentException("negative");
      }
      return offset;
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "malformed cursor");
    }
  }

  private static ResponseStatusException notFound(String message) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
  }
}
