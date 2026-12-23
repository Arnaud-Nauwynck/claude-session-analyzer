package ccsa.server.api;

import ccsa.core.schema.ColumnDef;
import ccsa.server.api.ExtractService.RowsPage;
import ccsa.server.export.RowWriter;
import ccsa.server.redact.RedactionService;
import ccsa.store.grid.GridRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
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
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Cross-session extract grids: rows, column schema, distinct filter values and full exports. */
@RestController
@RequestMapping("/api/v1/extracts")
@Tag(name = "extracts")
public class ExtractController {

  private final ExtractService extracts;
  private final RedactionService redaction;
  private final ObjectMapper mapper;

  public ExtractController(
      ExtractService extracts, RedactionService redaction, ObjectMapper mapper) {
    this.extracts = extracts;
    this.redaction = redaction;
    this.mapper = mapper;
  }

  /**
   * One extract the server serves.
   *
   * @param id the extract id, such as {@code E03}
   * @param title a short human-readable name
   */
  public record ExtractInfo(String id, String title) {}

  @GetMapping
  @Operation(operationId = "listExtracts", summary = "The extracts that have a grid")
  public List<ExtractInfo> list() {
    return ExtractCatalog.all().stream().map(e -> new ExtractInfo(e.id(), e.title())).toList();
  }

  @PostMapping("/{extractId}/query")
  @Operation(
      operationId = "queryExtract",
      summary = "Rows of one extract across sessions, in the AG Grid request format",
      description =
          "For E03, filterModel may also hold stats.<dimension> filters (pattern, group, tool,"
              + " project, session, model, agent, day, week), keeping the matched calls counted in"
              + " the pattern statistics rows with those values. The exports take them too.")
  public ResponseEntity<RowsPage> query(
      @PathVariable("extractId") String extractId,
      @RequestParam(name = "includeSubagents", defaultValue = "true") boolean includeSubagents,
      @RequestBody(required = false) GridRequest request) {
    ExtractCatalog.Entry e = extracts.entry(extractId);
    RowsPage page =
        extracts.query(e, ExtractService.withSubagentScope(e, request, includeSubagents));
    return redactionHeader().body(page);
  }

  @GetMapping("/{extractId}/schema")
  @Operation(
      operationId = "getExtractSchema",
      summary = "Column definitions of one extract: type, filter type, enum values, aggregations")
  public List<ColumnDef> schema(@PathVariable("extractId") String extractId) {
    return extracts.schema(extracts.entry(extractId));
  }

  @GetMapping("/{extractId}/values/{col}")
  @Operation(
      operationId = "getExtractValues",
      summary = "Distinct values of a filterable column, most frequent first (top 1,000)")
  public ResponseEntity<List<String>> values(
      @PathVariable("extractId") String extractId,
      @PathVariable("col") String col,
      @RequestParam(name = "q", required = false) String q) {
    List<String> values = extracts.values(extracts.entry(extractId), col, q);
    List<String> shown = values.stream().map(redaction::apply).toList();
    return redactionHeader().body(shown);
  }

  @GetMapping("/{extractId}/export")
  @Operation(
      operationId = "exportExtract",
      summary =
          "Streamed full-result export of an extract (csv, xlsx or json), honouring the grid filter"
              + " and sort model passed as JSON in the request parameter")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
              schema = @Schema(type = "string", format = "binary")))
  public ResponseEntity<StreamingResponseBody> exportGet(
      @PathVariable("extractId") String extractId,
      @RequestParam(name = "format", defaultValue = "csv") String format,
      @RequestParam(name = "includeSubagents", defaultValue = "true") boolean includeSubagents,
      @RequestParam(name = "request", required = false) String request) {
    return export(extracts.entry(extractId), format, includeSubagents, parseRequest(request));
  }

  @PostMapping("/{extractId}/export")
  @Operation(
      operationId = "exportExtractPost",
      summary = "Streamed full-result export of an extract, grid request in the body")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
              schema = @Schema(type = "string", format = "binary")))
  public ResponseEntity<StreamingResponseBody> exportPost(
      @PathVariable("extractId") String extractId,
      @RequestParam(name = "format", defaultValue = "csv") String format,
      @RequestParam(name = "includeSubagents", defaultValue = "true") boolean includeSubagents,
      @RequestBody(required = false) GridRequest request) {
    return export(extracts.entry(extractId), format, includeSubagents, request);
  }

  private ResponseEntity<StreamingResponseBody> export(
      ExtractCatalog.Entry e, String format, boolean includeSubagents, GridRequest request) {
    ExportFormat f = ExportFormat.parse(format);
    if (request != null && request.groupBy() != null && !request.groupBy().isEmpty()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "an export is not grouped");
    }
    // The query is built here, before any bytes are written, so bad filters are a 400.
    ExtractService.RowSource rows =
        extracts.export(e, ExtractService.withSubagentScope(e, request, includeSubagents));
    List<ColumnDef> columns = extracts.schema(e);
    String filename =
        e.id() + "-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "." + f.extension;
    StreamingResponseBody body =
        out -> {
          RowWriter writer = f.open(out, e, columns, mapper);
          boolean complete = false;
          try {
            rows.forEachRow(
                row -> {
                  try {
                    writer.write(row);
                  } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                  }
                });
            // Only a complete export is finished; a failed one ends without its closing bytes.
            writer.close();
            complete = true;
          } finally {
            if (!complete) {
              writer.abort();
            }
          }
        };
    return redactionHeader()
        .contentType(f.mediaType)
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
        .body(body);
  }

  private GridRequest parseRequest(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return mapper.readValue(json, GridRequest.class);
    } catch (JsonProcessingException ex) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "request is not a grid request", ex);
    }
  }

  /** The export formats, with their media types and file extensions. */
  enum ExportFormat {
    csv("csv", MediaType.parseMediaType("text/csv;charset=UTF-8")),
    xlsx(
        "xlsx",
        MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
    json("json", MediaType.APPLICATION_JSON);

    final String extension;
    final MediaType mediaType;

    ExportFormat(String extension, MediaType mediaType) {
      this.extension = extension;
      this.mediaType = mediaType;
    }

    static ExportFormat parse(String format) {
      for (ExportFormat f : values()) {
        if (f.name().equals(format)) {
          return f;
        }
      }
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported format " + format);
    }

    RowWriter open(
        OutputStream out, ExtractCatalog.Entry e, List<ColumnDef> columns, ObjectMapper mapper)
        throws IOException {
      return switch (this) {
        case csv -> RowWriter.csv(out, columns);
        case xlsx -> RowWriter.xlsx(out, e.id(), columns);
        case json -> RowWriter.json(out, mapper, columns);
      };
    }
  }

  private ResponseEntity.BodyBuilder redactionHeader() {
    return redaction.mark(ResponseEntity.ok());
  }
}
