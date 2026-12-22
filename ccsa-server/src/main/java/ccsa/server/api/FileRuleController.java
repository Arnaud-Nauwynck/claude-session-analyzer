package ccsa.server.api;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.FileRule;
import ccsa.server.jobs.Job;
import ccsa.server.jobs.JobService;
import ccsa.server.pattern.ServerPatterns;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.FileRuleRematch;
import ccsa.store.FileRuleStore;
import ccsa.store.FileRuleStore.Preview;
import ccsa.store.FileRuleStore.RuleDef;
import ccsa.store.FileRuleStore.Stored;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * User file-access rules (E18): CRUD and preview. The rules of the server's pattern file stay in
 * effect and are not listed. Every change starts a job that detects the files of the stored calls
 * again.
 */
@RestController
@RequestMapping("/api/v1/file-rules")
@Tag(name = "file-rules")
public class FileRuleController {

  /** Job kind of a file-rule re-match. */
  static final String JOB_KIND = "FILE_REMATCH";

  /** A rule as a client writes it; {@code enabled} null means enabled. */
  public record RuleInput(
      String pattern,
      String syntax,
      String kind,
      String from,
      String field,
      String parser,
      String regex,
      List<String> filter,
      Boolean enabled) {

    RuleDef toDef() {
      return new RuleDef(
          pattern,
          syntax == null ? "RULE" : syntax,
          kind,
          from,
          field,
          parser,
          regex,
          filter,
          enabled == null || enabled);
    }
  }

  /** A saved rule and the job that re-matches the stored calls. */
  public record SavedRule(Stored rule, long jobId) {}

  private final Database db;
  private final JobService jobs;
  private final ServerPatterns serverPatterns;
  private final RedactionService redaction;

  /** One re-match at a time, so that an older rule list never overwrites a newer one. */
  private final ReentrantLock lock = new ReentrantLock(true);

  public FileRuleController(
      Database db, JobService jobs, ServerPatterns serverPatterns, RedactionService redaction) {
    this.db = db;
    this.jobs = jobs;
    this.serverPatterns = serverPatterns;
    this.redaction = redaction;
  }

  @GetMapping
  @Operation(operationId = "listFileRules", summary = "The stored file-access rules")
  public List<Stored> list() {
    return FileRuleStore.list(db);
  }

  @GetMapping("/{id}")
  @Operation(operationId = "getFileRule")
  public Stored get(@PathVariable("id") long id) {
    return FileRuleStore.find(db, id)
        .orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown file rule: " + id));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "createFileRule", summary = "Creates a rule and starts a re-match job")
  public SavedRule create(@RequestBody RuleInput input) {
    RuleDef def = input.toDef();
    FileRule rule = def.compile();
    long id = FileRuleStore.insert(db, def);
    return new SavedRule(get(id), rematch(List.of(rule)).id());
  }

  @PutMapping("/{id}")
  @Operation(operationId = "updateFileRule", summary = "Replaces a rule and starts a re-match job")
  public SavedRule update(@PathVariable("id") long id, @RequestBody RuleInput input) {
    FileRule old = get(id).def().compile();
    RuleDef def = input.toDef();
    FileRule rule = def.compile();
    FileRuleStore.update(db, id, def);
    return new SavedRule(get(id), rematch(List.of(old, rule)).id());
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(operationId = "deleteFileRule", summary = "Deletes a rule and starts a re-match job")
  public Map<String, Long> delete(@PathVariable("id") long id) {
    FileRule old = get(id).def().compile();
    FileRuleStore.delete(db, id);
    return Map.of("jobId", rematch(List.of(old)).id());
  }

  @PostMapping("/preview")
  @Operation(
      operationId = "previewFileRule",
      summary = "Matches of an unsaved rule among the last 10,000 tool calls")
  public Preview preview(@RequestBody RuleInput input) {
    Preview p = FileRuleStore.preview(db, context(), input.toDef().compile());
    return new Preview(
        p.scanned(),
        p.matches(),
        p.samples().stream()
            .map(
                s ->
                    new FileRuleStore.Sample(
                        s.sessionId(),
                        s.entryUuid(),
                        s.toolUseId(),
                        s.agentId(),
                        s.tool(),
                        s.ts(),
                        redaction.apply(s.input()),
                        s.files().stream()
                            .map(
                                f ->
                                    new FileRuleStore.AddedFile(
                                        redaction.apply(f.path()), f.kind()))
                            .toList(),
                        s.resultReadable()))
            .toList());
  }

  private Job rematch(List<FileRule> changed) {
    return jobs.submit(
        JOB_KIND,
        progress -> {
          lock.lock();
          try {
            long total = callCount();
            // The rules are read here, so that the job applies the newest ones.
            FileRuleRematch.rematch(
                db,
                FileRuleStore.withStoredRules(db, context()),
                changed,
                scanned -> progress.update(scanned, total));
          } finally {
            lock.unlock();
          }
        });
  }

  private long callCount() {
    return ccsa.store.PatternCatalog.tools(db).stream()
        .mapToLong(ccsa.store.PatternCatalog.ToolCount::calls)
        .sum();
  }

  /** The context of the server's pattern file, for detecting the files of stored calls. */
  private ExtractContext context() {
    String env = System.getenv("CLAUDE_CONFIG_DIR");
    String home = System.getProperty("user.home");
    Path config = env != null && !env.isBlank() ? Path.of(env) : Path.of(home, ".claude");
    return ExtractContext.of(
            home,
            config.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        .withFileRules(serverPatterns.fileRules());
  }
}
