package ccsa.server.api;

import ccsa.core.capture.CaptureReader;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.digest.DigestRenderer;
import ccsa.core.extract.TodoFile;
import ccsa.core.extract.TodoFileReader;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.TextBlock;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.SourceFile;
import ccsa.server.api.ExtractService.RowsPage;
import ccsa.server.api.ExtractService.SessionRows;
import ccsa.server.pattern.ServerPatterns;
import ccsa.server.redact.RedactionService;
import ccsa.server.security.RevealPolicy;
import ccsa.store.Archive;
import ccsa.store.Database;
import ccsa.store.FileRuleStore;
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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * header {@value #REDACTION_HEADER} tells the UI whether it did.
 */
@RestController
@RequestMapping("/api/v1/sessions")
@Tag(name = "sessions")
public class SessionController {

  private static final Logger LOG = LoggerFactory.getLogger(SessionController.class);

  /** Response header carrying the redaction state: {@code enabled} or {@code disabled}. */
  public static final String REDACTION_HEADER = "X-Ccsa-Redaction";

  /** Response header saying that {@code reveal=true} would be honoured for this request. */
  public static final String REVEAL_HEADER = "X-Ccsa-Reveal";

  /** Largest timeline page a client may ask for. */
  public static final int MAX_TIMELINE_PAGE = 1000;

  /** Default timeline page size. */
  public static final int DEFAULT_TIMELINE_PAGE = 500;

  private static final String CURSOR_PREFIX = "o:";

  private static final List<String> CSV_COLUMNS =
      List.of(
          "kind",
          "ts",
          "session_id",
          "agent_id",
          "entry_uuid",
          "tool_use_id",
          "tool",
          "text",
          "input",
          "error_head");

  private final Database db;
  private final RedactionService redaction;
  private final ExtractService extracts;
  private final ServerPatterns serverPatterns;
  private final RevealPolicy revealPolicy;

  public SessionController(
      Database db,
      RedactionService redaction,
      ExtractService extracts,
      ServerPatterns serverPatterns,
      RevealPolicy revealPolicy) {
    this.revealPolicy = revealPolicy;
    this.db = db;
    this.redaction = redaction;
    this.extracts = extracts;
    this.serverPatterns = serverPatterns;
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
    return withRedaction(ResponseEntity.ok()).body(page);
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
    return withRedaction(ResponseEntity.ok()).body(detail);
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
    List<TimelineRow> all =
        conversation
            ? conversation(id, agentId)
            : agentId == null ? rows(id) : rowsOfAgent(id, agentId);
    int from = cursor == null ? 0 : decodeCursor(cursor);
    if (from > all.size()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursor is past the timeline");
    }
    int to = Math.min(all.size(), from + limit);
    List<TimelineItem> items = new ArrayList<>(to - from);
    for (TimelineRow row : all.subList(from, to)) {
      items.add(redact(row));
    }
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
    StringBuilder sb = new StringBuilder();
    sb.append(String.join(",", CSV_COLUMNS)).append('\n');
    for (TimelineRow row : rows(id)) {
      TimelineItem item = redact(row);
      List<String> cells =
          List.of(
              nullToEmpty(item.kind()),
              item.ts() == null ? "" : item.ts().toString(),
              id,
              nullToEmpty(item.agentId()),
              nullToEmpty(item.entryUuid()),
              nullToEmpty(item.toolUseId()),
              nullToEmpty(item.tool()),
              nullToEmpty(item.text()),
              nullToEmpty(item.input()),
              nullToEmpty(item.errorHead()));
      sb.append(cells.stream().map(SessionController::csvCell).collect(Collectors.joining(",")));
      sb.append('\n');
    }
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"session-" + sanitize(id) + "-timeline.csv\"")
        .header(REDACTION_HEADER, redaction.enabled() ? "enabled" : "disabled")
        .body(sb.toString());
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
    return withRedaction(ResponseEntity.ok()).body(extracts.sessionRows(e, id, includeSubagents));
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
    List<FileRef> refs = sessionFiles(id);
    if (refs.isEmpty()) {
      throw notFound("no session " + id);
    }
    List<Path> temps = new ArrayList<>();
    try {
      for (FileRef ref : refs) {
        Path file = readable(ref, temps);
        if (file == null) {
          continue;
        }
        String[] found = {null};
        SessionFileParser.parse(
            file,
            entry -> {
              if (found[0] == null && uuid.equals(entry.header().uuid())) {
                found[0] = entry.raw().toString();
              }
            });
        if (found[0] != null) {
          ResponseEntity.BodyBuilder ok =
              ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON);
          if (revealable) {
            ok.header(REVEAL_HEADER, "available");
          }
          if (reveal && revealable) {
            return ok.header(REDACTION_HEADER, "revealed")
                .cacheControl(CacheControl.noStore())
                .body(found[0]);
          }
          return withRedaction(ok).body(redaction.apply(found[0]));
        }
      }
      throw notFound("no entry " + uuid + " in session " + id);
    } catch (IOException e) {
      throw new IllegalStateException("cannot read entry " + uuid + " of session " + id, e);
    } finally {
      deleteAll(temps);
    }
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
    List<FileRef> refs = sessionFiles(id);
    if (refs.isEmpty()) {
      throw notFound("no session " + id);
    }
    List<Path> temps = new ArrayList<>();
    try {
      Session session = SessionAssembler.assemble(id, sourceFiles(refs, temps));
      ExtractContext ctx =
          ExtractContext.of(
                  System.getProperty("user.home"),
                  claudeConfigDir().toString(),
                  new FileSystemRepoRootResolver(),
                  Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
              .withFileRules(serverPatterns.fileRules())
              .withTodoFiles(todoFiles())
              .withCaptures(CaptureReader.directory(db.home().resolve("capture")));
      // Same rules as the index runs and the Files screens: the enabled stored file rules too.
      ctx = FileRuleStore.withStoredRules(db, ctx);
      String text = redaction.apply(DigestRenderer.render(session, ctx, f));
      MediaType type =
          f == DigestRenderer.Format.JSON
              ? MediaType.APPLICATION_JSON
              : MediaType.parseMediaType("text/markdown;charset=UTF-8");
      return withRedaction(ResponseEntity.ok()).contentType(type).body(text);
    } catch (IOException e) {
      throw new IllegalStateException("cannot read the files of session " + id, e);
    } finally {
      deleteAll(temps);
    }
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

  private List<TimelineRow> rows(String id) {
    try {
      if (!TimelineQuery.sessionExists(db, id)) {
        throw notFound("no session " + id);
      }
      return TimelineQuery.entries(db, id);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the timeline of session " + id, e);
    }
  }

  /** The stored rows of one agent, null for the main one. */
  private List<TimelineRow> rowsOfAgent(String id, String agentId) {
    return rows(id).stream().filter(r -> Objects.equals(r.agentId(), agentId)).toList();
  }

  /**
   * The stored rows of one agent (null: the main one), with its assistant text read from the JSONL
   * files. A session whose files are gone has no assistant text.
   */
  private List<TimelineRow> conversation(String id, String agentId) {
    List<TimelineRow> out = new ArrayList<>(rowsOfAgent(id, agentId));
    out.addAll(assistantText(id, agentId));
    // Stable: rows of one kind keep their stored order.
    out.sort(
        Comparator.comparing(
                TimelineRow::ts, Comparator.nullsLast(Comparator.<Instant>naturalOrder()))
            .thenComparingInt(r -> kindRank(r.kind())));
    return out;
  }

  private static int kindRank(String kind) {
    return switch (kind) {
      case "prompt" -> 0;
      case "assistant_text" -> 1;
      default -> 2;
    };
  }

  private List<TimelineRow> assistantText(String id, String agentId) {
    List<FileRef> refs = sessionFiles(id);
    List<Path> temps = new ArrayList<>();
    try {
      List<SourceFile> files = sourceFiles(refs, temps);
      if (files.isEmpty()) {
        return List.of();
      }
      List<TimelineRow> out = new ArrayList<>();
      for (SessionEntry se : SessionAssembler.assemble(id, files).entries()) {
        if (!Objects.equals(se.agentId(), agentId) || !(se.entry() instanceof AssistantEntry a)) {
          continue;
        }
        String text =
            a.message().content().stream()
                .filter(TextBlock.class::isInstance)
                .map(b -> ((TextBlock) b).text())
                .collect(Collectors.joining("\n\n"));
        if (!text.isBlank()) {
          out.add(
              new TimelineRow(
                  "assistant_text",
                  a.timestamp(),
                  agentId,
                  a.uuid(),
                  null,
                  null,
                  text,
                  null,
                  null));
        }
      }
      return out;
    } catch (IOException e) {
      LOG.warn("cannot read the assistant text of session {}: {}", id, e.getMessage());
      return List.of();
    } finally {
      deleteAll(temps);
    }
  }

  /** The parsed files of a session that are still readable, live or archived. */
  private static List<SourceFile> sourceFiles(List<FileRef> refs, List<Path> temps)
      throws IOException {
    List<SourceFile> files = new ArrayList<>();
    for (FileRef ref : refs) {
      Path file = readable(ref, temps);
      if (file != null) {
        files.add(SourceFile.read(file));
      }
    }
    return files;
  }

  /** A JSONL file of a session: the live path and, once archived, the archive path. */
  record FileRef(String path, String archived) {}

  private List<FileRef> sessionFiles(String id) {
    return sessionFiles(db, id);
  }

  static List<FileRef> sessionFiles(Database db, String id) {
    List<FileRef> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT path, archived_path FROM session_file WHERE session_id = ? ORDER BY path")) {
      ps.setString(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(new FileRef(rs.getString(1), rs.getString(2)));
        }
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the files of session " + id, e);
    }
  }

  /**
   * The readable JSONL of a file: the live file, else its decompressed archive copy, which is added
   * to {@code temps} and must be deleted by the caller. Null when neither exists.
   */
  static Path readable(FileRef ref, List<Path> temps) throws IOException {
    Path live = Path.of(ref.path());
    if (Files.isRegularFile(live)) {
      return live;
    }
    if (ref.archived() == null) {
      return null;
    }
    Path archived = Path.of(ref.archived());
    if (!Files.isRegularFile(archived)) {
      return null;
    }
    Path tmp = Files.createTempFile("ccsa-archive-", ".jsonl");
    temps.add(tmp);
    try (InputStream in = Archive.open(archived)) {
      Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    return tmp;
  }

  static void deleteAll(List<Path> temps) {
    for (Path p : temps) {
      try {
        Files.deleteIfExists(p);
      } catch (IOException ignored) {
        // a temp copy that cannot be removed is left for the OS to clean up
      }
    }
  }

  /**
   * The {@code todos/} files of the Claude config dir for the E09 cross-check. An unreadable
   * directory only disables the cross-check, so it is logged and yields no files.
   */
  private static List<TodoFile> todoFiles() {
    try {
      return TodoFileReader.read(claudeConfigDir());
    } catch (IOException e) {
      LOG.warn("cannot read todos/ of the Claude config dir: {}", e.getMessage());
      return List.of();
    }
  }

  private static Path claudeConfigDir() {
    String env = System.getenv("CLAUDE_CONFIG_DIR");
    if (env != null && !env.isBlank()) {
      return Path.of(env);
    }
    return Path.of(System.getProperty("user.home"), ".claude");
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

  private ResponseEntity.BodyBuilder withRedaction(ResponseEntity.BodyBuilder b) {
    return b.header(REDACTION_HEADER, redaction.enabled() ? "enabled" : "disabled");
  }

  private static ResponseStatusException notFound(String message) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
  }

  private TimelineItem redact(TimelineRow row) {
    return new TimelineItem(
        row.kind(),
        row.ts(),
        row.agentId(),
        row.entryUuid(),
        row.toolUseId(),
        row.tool(),
        redaction.apply(row.text()),
        redaction.apply(row.input()),
        redaction.apply(row.errorHead()));
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }

  /** RFC 4180 quoting: quote when the cell holds a comma, quote or line break. */
  static String csvCell(String s) {
    if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
      return s;
    }
    return "\"" + s.replace("\"", "\"\"") + "\"";
  }

  private static String sanitize(String id) {
    return id.replaceAll("[^A-Za-z0-9._-]", "_");
  }
}
