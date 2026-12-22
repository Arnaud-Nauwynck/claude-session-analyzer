package ccsa.server.api;

import ccsa.core.pattern.MatchMode;
import ccsa.server.api.PatternService.ImportMode;
import ccsa.server.api.PatternService.ImportResult;
import ccsa.server.api.PatternService.PatternInput;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.PatternCatalog;
import ccsa.store.PatternCatalog.Preview;
import ccsa.store.PatternCatalog.Sample;
import ccsa.store.PatternCatalog.Stored;
import ccsa.store.PatternCatalog.ToolCount;
import ccsa.store.PatternCatalog.Unclassified;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Tool pattern CRUD, preview, YAML import and export (E17). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "patterns")
public class PatternController {

  private static final String YAML = "application/yaml";

  /** One stored pattern. */
  public record Pattern(
      long id,
      String name,
      String group,
      String tool,
      String syntax,
      String expression,
      String field,
      String resultFilter,
      int priority,
      boolean enabled,
      int version,
      boolean builtin) {

    static Pattern of(Stored s) {
      var d = s.def();
      return new Pattern(
          s.id(),
          d.name(),
          d.group(),
          d.tool(),
          d.syntax().name(),
          d.expression(),
          d.field(),
          d.resultFilter().name(),
          d.priority(),
          d.enabled(),
          d.version(),
          s.builtin());
    }
  }

  /** A saved pattern and the job that re-matches the stored calls. */
  public record SavedPattern(Pattern pattern, long jobId) {}

  /** The global match mode: how many patterns a tool call is classified by. */
  public record MatchModeSetting(MatchMode mode) {}

  /** The mode now in force and the re-match job; {@code jobId} is null when nothing changed. */
  public record SavedMatchMode(MatchMode mode, Long jobId) {}

  private final PatternService patterns;
  private final RedactionService redaction;
  private final Database db;

  public PatternController(PatternService patterns, RedactionService redaction, Database db) {
    this.patterns = patterns;
    this.redaction = redaction;
    this.db = db;
  }

  @GetMapping("/patterns")
  @Operation(operationId = "listPatterns", summary = "All patterns, by group then name")
  public List<Pattern> list() {
    return patterns.list().stream().map(Pattern::of).toList();
  }

  @GetMapping("/patterns/match-mode")
  @Operation(operationId = "getMatchMode", summary = "The global match mode")
  public MatchModeSetting matchMode() {
    return new MatchModeSetting(patterns.matchMode());
  }

  @PutMapping("/patterns/match-mode")
  @Operation(
      operationId = "setMatchMode",
      summary = "Changes the global match mode and starts a re-match job")
  public SavedMatchMode setMatchMode(@RequestBody MatchModeSetting input) {
    Long jobId = patterns.setMatchMode(input.mode());
    return new SavedMatchMode(patterns.matchMode(), jobId);
  }

  @GetMapping("/patterns/{id}")
  @Operation(operationId = "getPattern")
  public Pattern get(@PathVariable("id") long id) {
    return Pattern.of(patterns.get(id));
  }

  @PostMapping("/patterns")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "createPattern", summary = "Creates a pattern and starts a re-match job")
  public SavedPattern create(@RequestBody PatternInput input) {
    var change = patterns.create(input);
    return new SavedPattern(Pattern.of(change.pattern()), change.jobId());
  }

  @PutMapping("/patterns/{id}")
  @Operation(
      operationId = "updatePattern",
      summary = "Replaces a pattern, bumps its version and starts a re-match job")
  public SavedPattern update(@PathVariable("id") long id, @RequestBody PatternInput input) {
    var change = patterns.update(id, input);
    return new SavedPattern(Pattern.of(change.pattern()), change.jobId());
  }

  @DeleteMapping("/patterns/{id}")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      operationId = "deletePattern",
      summary = "Disables a pattern and starts the job that re-matches its calls and removes it")
  public Map<String, Long> delete(@PathVariable("id") long id) {
    return Map.of("jobId", patterns.delete(id));
  }

  @PostMapping("/patterns/preview")
  @Operation(
      operationId = "previewPattern",
      summary = "Matches of an unsaved pattern among the last 10,000 tool calls")
  public Preview preview(@RequestBody PatternInput input) {
    Preview p = PatternCatalog.preview(db, patterns.compileForPreview(input));
    List<Sample> samples =
        p.samples().stream()
            .map(
                s ->
                    new Sample(
                        s.toolCallId(),
                        s.sessionId(),
                        s.entryUuid(),
                        s.toolUseId(),
                        s.agentId(),
                        s.tool(),
                        s.ts(),
                        s.status(),
                        redaction.apply(s.input())))
            .toList();
    return new Preview(p.scanned(), p.toolCalls(), p.matches(), p.share(), samples);
  }

  @PostMapping(
      value = "/patterns/import",
      consumes = {YAML, "application/x-yaml", "text/yaml", MediaType.TEXT_PLAIN_VALUE})
  @Operation(operationId = "importPatterns", summary = "Imports a YAML pattern file")
  public ImportResult importPatterns(
      @RequestBody String yaml, @RequestParam(name = "mode", defaultValue = "merge") String mode) {
    ImportMode m =
        switch (mode) {
          case "merge" -> ImportMode.merge;
          case "replace" -> ImportMode.replace;
          default ->
              throw new ResponseStatusException(
                  HttpStatus.BAD_REQUEST, "mode must be merge or replace");
        };
    return patterns.importYaml(yaml, m);
  }

  @GetMapping(value = "/patterns/export", produces = YAML + ";charset=UTF-8")
  @Operation(operationId = "exportPatterns", summary = "All patterns as a YAML pattern file")
  public String export() {
    return patterns.export();
  }

  @GetMapping("/patterns/unclassified")
  @Operation(
      operationId = "listUnclassifiedCommands",
      summary = "Most frequent unmatched commands, cut after their first two words")
  public List<Unclassified> unclassified(
      @RequestParam(name = "limit", defaultValue = "50") int limit) {
    if (limit < 1 || limit > 500) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be 1 to 500");
    }
    return PatternCatalog.unclassified(db, limit).stream()
        .map(
            u ->
                new Unclassified(
                    u.tool(),
                    redaction.apply(u.command()),
                    u.calls(),
                    redaction.apply(u.example())))
        .toList();
  }

  @GetMapping("/tools")
  @Operation(operationId = "listTools", summary = "Tool names seen, with call counts")
  public List<ToolCount> tools() {
    return PatternCatalog.tools(db);
  }
}
