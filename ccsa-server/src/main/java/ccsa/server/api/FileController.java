package ccsa.server.api;

import ccsa.server.api.ExtractService.RowsPage;
import ccsa.server.redact.RedactionService;
import ccsa.store.CallContext;
import ccsa.store.Database;
import ccsa.store.FileQuery;
import ccsa.store.FileQuery.Crumb;
import ccsa.store.FileQuery.FileFilter;
import ccsa.store.FileQuery.Kind;
import ccsa.store.FileQuery.Node;
import ccsa.store.FileQuery.PathType;
import ccsa.store.FileQuery.Scope;
import ccsa.store.grid.GridRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Files screens (E18). Every endpoint takes the standard filters as query parameters: {@code
 * from} and {@code to} (UTC days, {@code yyyy-MM-dd}, both inclusive), {@code session}, {@code
 * branch}, {@code pattern} (a tool pattern name), {@code source} ({@code all}, the default, or
 * {@code tool} to leave out the Bash heuristic) and {@code includeSubagents} (default true).
 */
@RestController
@RequestMapping("/api/v1/files")
@Tag(name = "files")
public class FileController {

  /** Lines of a tool result shown in the context of a call. */
  public static final int RESULT_HEAD_LINES = 40;

  /** The counter tiles of one path, with its breadcrumb. */
  public record Summary(
      long pathId,
      String project,
      String path,
      boolean isDir,
      String scope,
      List<Crumb> breadcrumb,
      Map<String, Object> counters) {}

  /** What surrounds one call; {@code resultTruncated} tells that the result has more lines. */
  public record Context(
      String sessionId,
      String toolUseId,
      String agentId,
      String entryUuid,
      String tool,
      Instant ts,
      String status,
      String input,
      String promptUuid,
      Instant promptTs,
      String prompt,
      String assistantText,
      String resultHead,
      boolean resultTruncated) {}

  private final Database db;
  private final RedactionService redaction;

  public FileController(Database db, RedactionService redaction) {
    this.db = db;
    this.redaction = redaction;
  }

  @PostMapping("/tree")
  @FileFilterParameters
  @Operation(
      operationId = "getFileTree",
      summary = "Children of a directory with all counters; without parentId, the repo roots")
  public List<Map<String, Object>> tree(
      @RequestParam(name = "parentId", required = false) Long parentId,
      @RequestParam(name = "depth", defaultValue = "1") int depth,
      @RequestParam(name = "project", required = false) String project,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params) {
    if (parentId != null) {
      node(parentId);
    }
    return FileRows.clean(
        FileQuery.tree(db, projectId(project), parentId, depth, filter(params)), redaction);
  }

  @PostMapping("/query")
  @FileFilterParameters
  @Operation(
      operationId = "queryFiles",
      summary = "Flat grid of files or directories with their counters (grid request format)")
  public RowsPage query(
      @RequestParam(name = "type", defaultValue = "file") String type,
      @RequestParam(name = "project", required = false) String project,
      @RequestParam(name = "under", required = false) Long under,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params,
      @RequestBody(required = false) GridRequest request) {
    if (under != null) {
      node(under);
    }
    var page =
        FileQuery.files(
            db,
            projectId(project),
            under,
            parse(PathType.class, "type", type),
            filter(params),
            request);
    return new RowsPage(FileRows.clean(page.rows(), redaction), page.lastRow());
  }

  @GetMapping("/{pathId}/summary")
  @FileFilterParameters
  @Operation(operationId = "getFileSummary", summary = "Counter tiles of one file or directory")
  public Summary summary(
      @PathVariable("pathId") long pathId,
      @RequestParam(name = "scope", defaultValue = "subtree") String scope,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params) {
    Node node = node(pathId);
    Scope s = parse(Scope.class, "scope", scope);
    List<Crumb> crumbs =
        FileQuery.breadcrumb(db, pathId).stream()
            .map(c -> new Crumb(c.id(), redaction.apply(c.name())))
            .toList();
    return new Summary(
        pathId,
        node.project(),
        redaction.apply(node.path()),
        node.isDir(),
        s.name().toLowerCase(Locale.ROOT),
        crumbs,
        FileRows.clean(FileQuery.summary(db, node, s, filter(params)), redaction));
  }

  @PostMapping("/{pathId}/messages/query")
  @FileFilterParameters
  @Operation(
      operationId = "queryFileMessages",
      summary = "Grid of the tool calls that targeted a file or directory, one row per call")
  public RowsPage messages(
      @PathVariable("pathId") long pathId,
      @RequestParam(name = "kind", required = false) String kind,
      @RequestParam(name = "scope", defaultValue = "subtree") String scope,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params,
      @RequestBody(required = false) GridRequest request) {
    var page =
        FileQuery.messages(
            db,
            node(pathId),
            parse(Scope.class, "scope", scope),
            kind == null || kind.isBlank() || kind.equalsIgnoreCase("all")
                ? null
                : parse(Kind.class, "kind", kind),
            filter(params),
            request);
    return new RowsPage(FileRows.clean(page.rows(), redaction), page.lastRow());
  }

  @GetMapping("/{pathId}/messages/{toolUseId}/context")
  @Operation(
      operationId = "getFileMessageContext",
      summary =
          "Triggering prompt, assistant text, input and result head of a call that targeted a path")
  public Context context(
      @PathVariable("pathId") long pathId,
      @PathVariable("toolUseId") String toolUseId,
      @RequestParam(name = "sessionId", required = false) String sessionId) {
    node(pathId);
    CallContext c =
        CallContext.read(db, pathId, toolUseId, sessionId)
            .orElseThrow(() -> notFound("no call " + toolUseId + " on path " + pathId));
    // Redacted before it is cut, so that a secret spanning the cut is still recognized.
    String result = redaction.apply(c.result());
    List<String> lines = result == null ? List.of() : result.lines().toList();
    boolean truncated = lines.size() > RESULT_HEAD_LINES;
    return new Context(
        c.sessionId(),
        c.toolUseId(),
        c.agentId(),
        c.entryUuid(),
        c.tool(),
        c.ts() == null ? null : c.ts().toInstant(),
        c.status(),
        redaction.apply(c.input()),
        c.promptUuid(),
        c.promptTs() == null ? null : c.promptTs().toInstant(),
        redaction.apply(c.prompt()),
        redaction.apply(c.assistantText()),
        truncated ? String.join("\n", lines.subList(0, RESULT_HEAD_LINES)) : result,
        truncated);
  }

  @GetMapping("/{pathId}/series")
  @FileFilterParameters
  @Operation(operationId = "getFileSeries", summary = "Events per kind per day or ISO week")
  public List<Map<String, Object>> series(
      @PathVariable("pathId") long pathId,
      @RequestParam(name = "bucket", defaultValue = "day") String bucket,
      @RequestParam(name = "scope", defaultValue = "subtree") String scope,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params) {
    if (!bucket.equals("day") && !bucket.equals("week")) {
      throw badRequest("bucket must be day or week");
    }
    return FileQuery.series(
        db,
        node(pathId),
        parse(Scope.class, "scope", scope),
        bucket.equals("week"),
        filter(params));
  }

  @GetMapping("/{pathId}/sessions")
  @FileFilterParameters
  @Operation(
      operationId = "getFileSessions",
      summary = "Sessions that touched a file or directory, with counts per kind")
  public List<Map<String, Object>> sessions(
      @PathVariable("pathId") long pathId,
      @RequestParam(name = "scope", defaultValue = "subtree") String scope,
      @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> params) {
    return FileRows.clean(
        FileQuery.sessions(db, node(pathId), parse(Scope.class, "scope", scope), filter(params)),
        redaction);
  }

  private Node node(long pathId) {
    return FileQuery.node(db, pathId).orElseThrow(() -> notFound("no path " + pathId));
  }

  private Long projectId(String encodedDir) {
    if (encodedDir == null || encodedDir.isBlank()) {
      return null;
    }
    return FileQuery.projectId(db, encodedDir)
        .orElseThrow(() -> notFound("no project " + encodedDir));
  }

  private static FileFilter filter(MultiValueMap<String, String> params) {
    LocalDate from = day(params, "from");
    LocalDate to = day(params, "to");
    String source = text(params, "source");
    if (source != null && !source.equals("all") && !source.equals("tool")) {
      throw badRequest("source must be all or tool");
    }
    String subagents = text(params, "includeSubagents");
    if (subagents != null && !subagents.equals("true") && !subagents.equals("false")) {
      throw badRequest("includeSubagents must be true or false");
    }
    return new FileFilter(
        from == null ? null : from.atStartOfDay().atOffset(ZoneOffset.UTC),
        to == null ? null : to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC),
        text(params, "session"),
        text(params, "branch"),
        text(params, "pattern"),
        "tool".equals(source),
        !"false".equals(subagents));
  }

  private static String text(MultiValueMap<String, String> params, String name) {
    String v = params.getFirst(name);
    return v == null || v.isBlank() ? null : v;
  }

  private static LocalDate day(MultiValueMap<String, String> params, String name) {
    String v = text(params, name);
    if (v == null) {
      return null;
    }
    try {
      return LocalDate.parse(v);
    } catch (DateTimeParseException e) {
      throw badRequest(name + " must be a date, yyyy-MM-dd");
    }
  }

  private static <E extends Enum<E>> E parse(Class<E> type, String name, String value) {
    for (E e : type.getEnumConstants()) {
      if (e.name().equalsIgnoreCase(value)) {
        return e;
      }
    }
    throw badRequest("unknown " + name + ": " + value);
  }

  private static ResponseStatusException badRequest(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }

  private static ResponseStatusException notFound(String message) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
  }
}
