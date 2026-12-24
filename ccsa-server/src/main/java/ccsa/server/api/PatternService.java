package ccsa.server.api;

import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternFile;
import ccsa.core.pattern.PatternFiles;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import ccsa.server.jobs.Job;
import ccsa.server.jobs.JobService;
import ccsa.server.pattern.ServerPatterns;
import ccsa.store.Database;
import ccsa.store.PatternCatalog;
import ccsa.store.PatternCatalog.Stored;
import ccsa.store.PatternStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Edits the stored patterns (E17) and starts the re-match job of each change.
 *
 * <p>One lock covers every edit and every re-match: a re-match writes the definitions it read back
 * to the {@code pattern} table, so an edit made while it runs would be undone. An edit therefore
 * waits for a running re-match.
 */
@Service
public class PatternService {

  /** Job kind of a pattern re-match. */
  static final String JOB_KIND = "REMATCH";

  /**
   * A pattern as a client writes it.
   *
   * @param tool a tool name glob; null means every tool
   * @param resultFilter null means any outcome
   * @param enabled null means enabled
   */
  public record PatternInput(
      String name,
      String group,
      String tool,
      Syntax syntax,
      String expression,
      String field,
      ResultFilter resultFilter,
      int priority,
      Boolean enabled) {

    PatternDef toDef(int version) {
      return new PatternDef(
          name == null ? null : name.strip(),
          blankToNull(group),
          tool == null || tool.isBlank() ? "*" : tool,
          syntax,
          expression,
          blankToNull(field),
          resultFilter == null ? ResultFilter.ANY : resultFilter,
          priority,
          enabled == null || enabled,
          version);
    }

    private static String blankToNull(String s) {
      return s == null || s.isBlank() ? null : s;
    }
  }

  /** How an import treats the patterns that the file does not name. */
  public enum ImportMode {
    /** Keeps them. */
    merge,
    /** Deletes them. */
    replace
  }

  /** The outcome of an import; {@code jobId} is null when nothing changed. */
  public record ImportResult(int created, int updated, int deleted, Long jobId) {}

  /** A changed pattern and the id of its re-match job. */
  public record Change(Stored pattern, long jobId) {}

  private final Database db;
  private final JobService jobs;
  private final ServerPatterns serverPatterns;
  private final ReentrantLock lock = new ReentrantLock(true);

  public PatternService(Database db, JobService jobs, ServerPatterns serverPatterns) {
    this.db = db;
    this.jobs = jobs;
    this.serverPatterns = serverPatterns;
  }

  List<Stored> list() {
    return PatternCatalog.list(db);
  }

  /** The mode set through the API, or else the one of the pattern file. */
  MatchMode matchMode() {
    return PatternCatalog.matchMode(db).orElse(serverPatterns.patterns().mode());
  }

  /**
   * Changes the global match mode and re-matches every enabled pattern.
   *
   * @return the id of the re-match job; null when the mode is already in force
   */
  Long setMatchMode(MatchMode mode) {
    if (mode == null) {
      throw new IllegalArgumentException("mode must be FIRST or ALL");
    }
    lock.lock();
    try {
      if (mode == matchMode()) {
        return null;
      }
      PatternCatalog.setMatchMode(db, mode);
      List<String> names =
          list().stream()
              .map(Stored::def)
              .filter(PatternDef::enabled)
              .map(PatternDef::name)
              .toList();
      return rematch(names, List.of()).id();
    } finally {
      lock.unlock();
    }
  }

  Stored get(long id) {
    return PatternCatalog.find(db, id)
        .orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown pattern: " + id));
  }

  Change create(PatternInput input) {
    PatternDef def = input.toDef(1);
    validate(def);
    lock.lock();
    try {
      requireFreeName(def.name(), null);
      long id = PatternCatalog.insert(db, def);
      return new Change(get(id), rematch(List.of(def.name()), List.of()).id());
    } finally {
      lock.unlock();
    }
  }

  Change update(long id, PatternInput input) {
    lock.lock();
    try {
      Stored old = get(id);
      PatternDef def = input.toDef(old.def().version() + 1);
      validate(def);
      requireFreeName(def.name(), id);
      PatternCatalog.update(db, id, def);
      return new Change(get(id), rematch(List.of(def.name()), List.of()).id());
    } finally {
      lock.unlock();
    }
  }

  /** Disables the pattern at once; the job gives its calls back and then removes it. */
  long delete(long id) {
    lock.lock();
    try {
      Stored old = get(id);
      PatternCatalog.apply(db, List.of(), Map.of(), List.of(id));
      return rematch(List.of(old.def().name()), List.of(id)).id();
    } finally {
      lock.unlock();
    }
  }

  /** Finishes the deletions that a stopped server left behind. */
  @EventListener(ApplicationReadyEvent.class)
  void resumeDeletions() {
    lock.lock();
    try {
      List<Stored> pending = PatternCatalog.pendingDeletions(db);
      if (!pending.isEmpty()) {
        rematch(
            pending.stream().map(s -> s.def().name()).toList(),
            pending.stream().map(Stored::id).toList());
      }
    } finally {
      lock.unlock();
    }
  }

  /** The unsaved pattern compiled alone, whether or not it is enabled. */
  PatternSet compileForPreview(PatternInput input) {
    String name = input.name() == null || input.name().isBlank() ? "preview" : input.name();
    PatternDef d = input.toDef(1);
    PatternDef def =
        new PatternDef(
            name,
            d.group(),
            d.tool(),
            d.syntax(),
            d.expression(),
            d.field(),
            d.resultFilter(),
            d.priority(),
            true,
            1);
    return PatternCompiler.compile(List.of(def), matchMode());
  }

  /** Every stored pattern as a YAML pattern file; the built-in ones are written out. */
  String export() {
    return PatternFiles.write(
        new PatternFile(
            PatternFile.CURRENT_VERSION,
            matchMode(),
            false,
            list().stream().map(Stored::def).toList()));
  }

  ImportResult importYaml(String yaml, ImportMode mode) {
    PatternFile file = PatternFiles.read(yaml);
    // A merge adds what the file defines; a replace makes the file's effective set the whole set.
    List<PatternDef> wanted =
        mode == ImportMode.merge ? file.patterns() : PatternLibrary.effective(file);
    validateAll(wanted);
    lock.lock();
    try {
      Map<String, Stored> existing = new LinkedHashMap<>();
      list().forEach(s -> existing.put(s.def().name(), s));
      List<String> changed = new ArrayList<>();
      List<PatternDef> inserts = new ArrayList<>();
      Map<Long, PatternDef> updates = new LinkedHashMap<>();
      for (PatternDef d : wanted) {
        Stored old = existing.remove(d.name());
        if (old == null) {
          inserts.add(d);
        } else if (sameButVersion(old.def(), d)) {
          continue;
        } else {
          updates.put(old.id(), withVersion(d, old.def().version() + 1));
        }
        changed.add(d.name());
      }
      List<Long> removed = new ArrayList<>();
      if (mode == ImportMode.replace) {
        for (Stored s : existing.values()) {
          changed.add(s.def().name());
          removed.add(s.id());
        }
      }
      PatternCatalog.apply(db, inserts, updates, removed);
      Long jobId = changed.isEmpty() ? null : rematch(changed, removed).id();
      return new ImportResult(inserts.size(), updates.size(), removed.size(), jobId);
    } finally {
      lock.unlock();
    }
  }

  private Job rematch(List<String> names, List<Long> removedIds) {
    return jobs.submit(
        JOB_KIND,
        progress -> {
          lock.lock();
          try {
            PatternSet full =
                PatternCompiler.compile(list().stream().map(Stored::def).toList(), matchMode());
            long[] done = {0};
            long[] calls = {
              PatternCatalog.tools(db).stream().mapToLong(PatternCatalog.ToolCount::calls).sum()
            };
            long total = calls[0] * names.size();
            for (String name : names) {
              PatternStore.RematchStats stats =
                  PatternStore.rematch(
                      db, full, name, scanned -> progress.update(done[0] + scanned, total));
              done[0] += stats.callsScanned();
            }
            removedIds.forEach(id -> PatternCatalog.delete(db, id));
          } finally {
            lock.unlock();
          }
        });
  }

  private void requireFreeName(String name, Long ownId) {
    if (PatternCatalog.findByName(db, name)
        .filter(s -> !((Long) s.id()).equals(ownId))
        .isPresent()) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "a pattern named " + name + " already exists");
    }
  }

  /** Compiles the pattern, enabled or not, so that every stored pattern is usable. */
  private void validate(PatternDef d) {
    validateAll(List.of(d));
  }

  private void validateAll(List<PatternDef> defs) {
    for (PatternDef d : defs) {
      if (PatternId.UNCLASSIFIED_NAME.equals(d.name())) {
        throw new IllegalArgumentException("reserved pattern name: " + d.name());
      }
    }
    PatternCompiler.compile(defs.stream().map(d -> enabled(d)).toList(), matchMode());
  }

  private static PatternDef enabled(PatternDef d) {
    return new PatternDef(
        d.name(),
        d.group(),
        d.tool(),
        d.syntax(),
        d.expression(),
        d.field(),
        d.resultFilter(),
        d.priority(),
        true,
        d.version());
  }

  private static PatternDef withVersion(PatternDef d, int version) {
    return new PatternDef(
        d.name(),
        d.group(),
        d.tool(),
        d.syntax(),
        d.expression(),
        d.field(),
        d.resultFilter(),
        d.priority(),
        d.enabled(),
        version);
  }

  private static boolean sameButVersion(PatternDef a, PatternDef b) {
    return withVersion(a, 0).equals(withVersion(b, 0));
  }
}
