package ccsa.store;

import ccsa.core.capture.CaptureLog;
import ccsa.core.capture.CaptureReader;
import ccsa.core.context.ExtractContext;
import ccsa.core.drift.DriftReport;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.model.Entry;
import ccsa.core.parse.ParseResult;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.session.PredecessorResolver;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;

/**
 * Incremental indexing of the local Claude Code sessions into the database.
 *
 * <p>Steps of {@link #index}:
 *
 * <ol>
 *   <li><b>Discover</b>: {@code projects/<enc>/<sessionId>.jsonl} and {@code
 *       projects/<enc>/<sessionId>/subagents/agent-<agentId>.jsonl}. Only files are read; nothing
 *       under the config directory is written. The capture log of a session, {@code
 *       capture/<sessionId>.jsonl} of the ccsa home (ccsa-hook), is a further source of it.
 *   <li><b>Change detection</b> against {@code session_file} (path, size, mtime, head hash). A
 *       session is unchanged when every file matches its row and no row of the session lacks a
 *       file. Any other case makes the session dirty.
 *   <li><b>Parse, assemble and extract</b> every dirty session on a virtual thread, bounded by a
 *       semaphore (default: number of processors). The whole session is re-parsed, not only the
 *       appended lines: the parser can resume at {@code last_offset}, but assembly needs every
 *       entry of the session (uuid dedup, tree, subagent links), so keeping the state would cost
 *       more than re-reading. A re-parse also covers the shrunk-file and changed-head cases. The
 *       rows are written by {@link IngestWriter} in one transaction per session on the single
 *       writer thread.
 *   <li><b>Resumed predecessors</b> are resolved through the database ({@link #dbResolver}), not by
 *       reading other session files.
 *   <li><b>Record</b> one {@code ingest_run} row with the counts and the merged drift report.
 * </ol>
 *
 * <p>A session that fails (for example a malformed file) is reported in {@link Report#errors()} and
 * does not stop the others. Its {@code session_file} rows are left as they were, so the next run
 * retries it.
 */
public final class Indexer {

  /** Prefix of subagent file names, stripped to get the agent id. */
  static final String AGENT_PREFIX = "agent-";

  /** Project directory used for an archived session that no indexed row names. */
  static final String ARCHIVED_PROJECT = "archived";

  /** Bytes hashed for the head hash of a file. */
  static final int HEAD_HASH_BYTES = 4096;

  /** Tables deleted by {@code --rebuild}, children before parents. */
  static final List<String> REBUILD_DELETE_ORDER =
      List.of(
          "pattern_stat_day",
          "tool_call_match",
          "dir_stat",
          "dir_total",
          "dir_dirty",
          "path_closure",
          "path",
          "error_event",
          "plan",
          "task_event",
          "compaction",
          "file_event",
          "bash_side_effect",
          "capture_file",
          "bash_cmd",
          "prompt",
          "assistant_text",
          "tool_call",
          "assistant_turn",
          "agent",
          "session",
          "session_file",
          "project");

  private final Database db;
  private final ExtractorRegistry registry;
  private final ExtractContext ctx;
  private final int parallelism;
  private final Archive archive;

  /** Creates an indexer that parses at most {@code availableProcessors()} sessions at once. */
  public Indexer(Database db, ExtractorRegistry registry, ExtractContext ctx) {
    this(db, registry, ctx, Runtime.getRuntime().availableProcessors());
  }

  /**
   * An indexer without archiving.
   *
   * @param parallelism the number of sessions parsed at the same time (at least 1)
   */
  public Indexer(Database db, ExtractorRegistry registry, ExtractContext ctx, int parallelism) {
    this(db, registry, ctx, parallelism, null);
  }

  /**
   * @param parallelism the number of sessions parsed at the same time (at least 1)
   * @param archive where each indexed file is copied compressed, or null to not archive
   */
  public Indexer(
      Database db,
      ExtractorRegistry registry,
      ExtractContext ctx,
      int parallelism,
      Archive archive) {
    if (parallelism < 1) {
      throw new IllegalArgumentException("parallelism < 1: " + parallelism);
    }
    this.db = Objects.requireNonNull(db, "db");
    this.registry = Objects.requireNonNull(registry, "registry");
    this.ctx = Objects.requireNonNull(ctx, "ctx");
    this.parallelism = parallelism;
    this.archive = archive;
  }

  /**
   * The outcome of one run.
   *
   * @param runId the id of the {@code ingest_run} row
   * @param sessionsFound sessions with a main file under the config directory
   * @param sessionsIndexed sessions parsed and written in this run
   * @param sessionsUnchanged sessions skipped because no file changed
   * @param sessionsFailed sessions that could not be indexed (see {@code errors})
   * @param files source files of all found sessions
   * @param entries entries parsed in this run
   * @param skippedLines complete lines of this run that were not entries
   * @param driftCount number of drift findings in the merged report
   * @param durationMs wall time of the run
   * @param rebuilt whether the data tables were cleared first
   * @param errors one message per failed session, in session order
   */
  public record Report(
      long runId,
      int sessionsFound,
      int sessionsIndexed,
      int sessionsUnchanged,
      int sessionsFailed,
      int files,
      long entries,
      long skippedLines,
      int driftCount,
      long durationMs,
      boolean rebuilt,
      List<String> errors) {

    public Report {
      errors = List.copyOf(errors);
    }
  }

  /**
   * A main session file with the subagent files that belong to it.
   *
   * @param main the live path of the main file (the key in {@code session_file}), may be absent
   *     from disk when it is only archived
   * @param subagents the live paths of the subagent files
   * @param archives archive copies of the files that are not on disk, by live path
   */
  record SessionFiles(
      String sessionId, String project, Path main, List<Path> subagents, Map<Path, Path> archives) {

    /** The main file first, then the subagent files. */
    List<Path> allFiles() {
      List<Path> all = new ArrayList<>();
      all.add(main);
      all.addAll(subagents);
      return all;
    }
  }

  /**
   * The state of one file before parsing. {@code path} is the live path; {@code archive} is the
   * archive copy read instead when the live file does not exist, and null otherwise.
   */
  record FileState(
      Path path,
      String sessionId,
      String agentId,
      long size,
      Instant mtime,
      String headHash,
      Path archive) {}

  /** One row of {@code session_file}. */
  record StoredFile(String sessionId, long size, Instant mtime, String headHash) {}

  /** Result of indexing one session. */
  private record SessionOutcome(
      String sessionId,
      int files,
      long entries,
      long skippedLines,
      DriftReport drift,
      String error) {}

  /**
   * A session parsed and extracted, waiting for its chunk to be written. {@code write} is null when
   * parsing failed, and then {@code error} says why. {@code dangling} are the parent uuids outside
   * the session of one for which no parent was found yet.
   */
  private record Prepared(
      String sessionId,
      int files,
      long entries,
      long skippedLines,
      DriftReport drift,
      IngestWriter.PreparedSession write,
      String error,
      List<String> dangling) {

    SessionOutcome outcome() {
      return new SessionOutcome(sessionId, files, entries, skippedLines, drift, error);
    }
  }

  /** Most sessions written in one transaction. */
  static final int CHUNK_MAX_SESSIONS = 32;

  /**
   * Most source bytes written in one transaction. The extracted rows of a chunk are held in memory
   * until its write is done, so this bounds the heap used by the writer.
   */
  static final long CHUNK_MAX_BYTES = 8L * 1024 * 1024;

  /**
   * Indexes every local session under {@code configDir}.
   *
   * @param configDir the Claude config directory (holds {@code projects/})
   * @param rebuild when true, the session data tables are cleared first, so everything is re-read
   * @param progress receives one line per indexed or failed session; may be a no-op
   */
  public Report index(Path configDir, boolean rebuild, Consumer<String> progress)
      throws IOException {
    return index(configDir, rebuild, progress, (done, total) -> {});
  }

  /** How far a run is: {@code done} of the {@code total} changed sessions are written. */
  @FunctionalInterface
  public interface SessionCount {
    void update(int done, int total);
  }

  /**
   * As {@link #index(Path, boolean, Consumer)}, also counting the changed sessions as they are
   * written.
   *
   * @param count called on the calling thread once the changed sessions are known, then after each
   *     written chunk
   */
  public Report index(
      Path configDir, boolean rebuild, Consumer<String> progress, SessionCount count)
      throws IOException {
    Objects.requireNonNull(progress, "progress");
    Objects.requireNonNull(count, "count");
    // A first index and a rebuild load everything: the full-text index is built once, at the end.
    boolean bulk = rebuild || storedFiles().isEmpty();
    try (FullTextIndex fullText = FullTextIndex.suspendIf(db, bulk)) {
      return index(configDir, rebuild, progress, count, fullText);
    }
  }

  private Report index(
      Path configDir,
      boolean rebuild,
      Consumer<String> progress,
      SessionCount count,
      FullTextIndex fullText)
      throws IOException {
    long started = System.nanoTime();
    Instant startedAt = Instant.now();
    // A rebuild that did not finish left sessions out, some possibly only in the archive: this run
    // completes it.
    boolean pending = rebuildPending();
    boolean allArchived = archive != null && (rebuild || pending);
    Map<String, String> projectOf = indexedProjects();
    if (rebuild) {
      setRebuildPending(true);
      clearData();
      progress.accept("rebuild: cleared the indexed data");
    } else if (pending) {
      progress.accept("completing an interrupted rebuild");
    }
    // Built-in patterns are idempotent to seed; ingest classifies against the stored patterns.
    PatternStore.seedBuiltins(db);
    // The stored file rules apply to every session, as after a re-match of each of them.
    ExtractContext runCtx = FileRuleStore.withStoredRules(db, ctx);
    Set<String> outdated = outdatedSessions();
    List<SessionFiles> sessions = discover(configDir);
    if (archive != null) {
      // Archived subagents of the sessions on disk are always used; whole sessions only when they
      // must be read again.
      sessions =
          SessionDiscovery.withArchived(
              configDir, archive, sessions, projectOf, id -> allArchived || outdated.contains(id));
    }
    Map<String, StoredFile> stored = storedFiles();
    Set<String> known = new HashSet<>();
    sessions.forEach(s -> known.add(s.sessionId()));
    stored.values().forEach(f -> known.add(f.sessionId()));
    Map<String, StoredFile> storedCaptures = storedCaptures();
    Map<String, FileState> captures = new HashMap<>();

    List<SessionFiles> dirty = new ArrayList<>();
    int unchanged = 0;
    int files = 0;
    List<String> errors = new ArrayList<>();
    Map<String, List<FileState>> statesOfDirty = new HashMap<>();
    for (SessionFiles s : sessions) {
      List<FileState> states = new ArrayList<>();
      FileState capture = null;
      try {
        for (Path p : s.allFiles()) {
          states.add(
              stat(p, s.sessionId(), agentIdOf(p), s.archives().get(p), stored.get(p.toString())));
        }
        Path log = captureDir().resolve(CaptureReader.fileName(s.sessionId()));
        if (Files.isRegularFile(log)) {
          capture = stat(log, s.sessionId(), null, null);
        }
      } catch (IOException | RuntimeException e) {
        // An unreadable file fails only its own session; the others are still indexed.
        String error = s.sessionId() + ": " + describe(e);
        errors.add(error);
        progress.accept("failed " + error);
        continue;
      }
      files += states.size();
      if (isDirty(s, states, stored)
          || outdated.contains(s.sessionId())
          || captureChanged(capture, storedCaptures.get(s.sessionId()))) {
        dirty.add(s);
        statesOfDirty.put(s.sessionId(), states);
        if (capture != null) {
          captures.put(s.sessionId(), capture);
        }
      } else {
        unchanged++;
      }
    }

    count.update(0, dirty.size());
    List<SessionOutcome> outcomes = new ArrayList<>();
    // Sessions without a parent yet that point at entries they do not hold.
    Map<String, List<String>> orphans = new LinkedHashMap<>();
    IngestWriter writer = new IngestWriter(db);
    Semaphore permits = new Semaphore(parallelism);
    // Chunks are written one at a time on this thread, while the next chunk is being parsed. The
    // writes themselves run on the database writer thread (see Database.write).
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        ExecutorService flusher = Executors.newSingleThreadExecutor()) {
      Future<List<SessionOutcome>> pendingWrite = null;
      for (List<SessionFiles> chunk : chunksOf(dirty, statesOfDirty)) {
        List<Future<Prepared>> parsing = new ArrayList<>();
        for (SessionFiles s : chunk) {
          List<FileState> states = statesOfDirty.get(s.sessionId());
          parsing.add(
              pool.submit(
                  () -> {
                    permits.acquire();
                    try {
                      return prepareSession(s, states, captures.get(s.sessionId()), runCtx, known);
                    } finally {
                      permits.release();
                    }
                  }));
        }
        List<Prepared> prepared = new ArrayList<>(chunk.size());
        for (Future<Prepared> f : parsing) {
          Prepared p = await(f);
          prepared.add(p);
          if (!p.dangling().isEmpty()) {
            orphans.put(p.sessionId(), p.dangling());
          }
        }
        if (pendingWrite != null) {
          outcomes.addAll(await(pendingWrite));
          count.update(outcomes.size(), dirty.size());
        }
        pendingWrite = flusher.submit(() -> writeChunk(writer, prepared));
      }
      if (pendingWrite != null) {
        outcomes.addAll(await(pendingWrite));
        count.update(outcomes.size(), dirty.size());
      }
    }

    // A predecessor written after its successor was prepared is only known now.
    resolveParents(orphans);
    // Once for the whole run; also repairs what a killed run left stale.
    writer.refreshDirtyDirStats();
    setRebuildPending(false);
    // Here, not only on close, so that the duration of the run includes it.
    fullText.close();

    int indexed = 0;
    long entries = 0;
    long skipped = 0;
    DriftReport drift = new DriftReport();
    for (SessionOutcome o : outcomes) {
      if (o.error() != null) {
        errors.add(o.sessionId() + ": " + o.error());
        progress.accept("failed " + o.sessionId() + ": " + o.error());
        continue;
      }
      indexed++;
      entries += o.entries();
      skipped += o.skippedLines();
      drift = drift.merge(o.drift());
      progress.accept("indexed " + o.sessionId() + " (" + o.files() + " files)");
    }
    int driftCount = driftCount(drift);
    long durationMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
    long runId =
        recordRun(startedAt, files, entries, skipped, driftCount, durationMs, drift, configDir);
    return new Report(
        runId,
        sessions.size(),
        indexed,
        unchanged,
        errors.size(),
        files,
        entries,
        skipped,
        driftCount,
        durationMs,
        rebuild,
        errors);
  }

  private static <T> T await(Future<T> f) throws IOException {
    try {
      return f.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while indexing", e);
    } catch (ExecutionException e) {
      throw new IOException("indexing task failed", e.getCause());
    }
  }

  /**
   * Splits the dirty sessions, in order, into chunks of at most {@link #CHUNK_MAX_SESSIONS}
   * sessions and {@link #CHUNK_MAX_BYTES} source bytes (a chunk always has at least one session).
   */
  static List<List<SessionFiles>> chunksOf(
      List<SessionFiles> dirty, Map<String, List<FileState>> statesOfDirty) {
    List<List<SessionFiles>> chunks = new ArrayList<>();
    List<SessionFiles> current = new ArrayList<>();
    long bytes = 0;
    for (SessionFiles s : dirty) {
      long size = statesOfDirty.get(s.sessionId()).stream().mapToLong(FileState::size).sum();
      if (!current.isEmpty()
          && (current.size() >= CHUNK_MAX_SESSIONS || bytes + size > CHUNK_MAX_BYTES)) {
        chunks.add(current);
        current = new ArrayList<>();
        bytes = 0;
      }
      current.add(s);
      bytes += size;
    }
    if (!current.isEmpty()) {
      chunks.add(current);
    }
    return chunks;
  }

  /**
   * Writes a chunk in one transaction, so a killed run leaves none of its sessions half written.
   * When that transaction fails, each session of the chunk is written in its own transaction, so
   * one bad session fails only itself. Returns one outcome per session, in order.
   */
  private static List<SessionOutcome> writeChunk(IngestWriter writer, List<Prepared> chunk) {
    List<IngestWriter.PreparedSession> batch = new ArrayList<>();
    for (Prepared p : chunk) {
      if (p.write() != null) {
        batch.add(p.write());
      }
    }
    boolean batchOk = batch.isEmpty();
    if (!batchOk) {
      try {
        writer.writeBatch(batch);
        batchOk = true;
      } catch (RuntimeException e) {
        // Rolled back by the failed transaction; retried one session at a time below.
      }
    }
    List<SessionOutcome> outcomes = new ArrayList<>(chunk.size());
    for (Prepared p : chunk) {
      if (p.write() == null) {
        outcomes.add(p.outcome());
      } else if (batchOk) {
        outcomes.add(p.outcome());
      } else {
        try {
          writer.writeBatch(List.of(p.write()));
          outcomes.add(p.outcome());
        } catch (RuntimeException e) {
          outcomes.add(
              new SessionOutcome(p.sessionId(), p.files(), 0, 0, new DriftReport(), describe(e)));
        }
      }
    }
    return outcomes;
  }

  /** Parses, assembles and extracts one session, without writing it. Failures are returned. */
  private Prepared prepareSession(
      SessionFiles s,
      List<FileState> states,
      FileState capture,
      ExtractContext runCtx,
      Set<String> known) {
    try {
      DriftReport drift = new DriftReport();
      List<SourceFile> sources = new ArrayList<>();
      List<IngestWriter.SourceFileState> rows = new ArrayList<>();
      Map<String, String> archived = new HashMap<>();
      long entries = 0;
      long skipped = 0;
      for (FileState st : states) {
        List<Entry> parsed = new ArrayList<>();
        ParseResult result;
        if (st.archive() == null) {
          result = SessionFileParser.parse(st.path(), parsed::add);
        } else {
          try (InputStream in = Archive.open(st.archive())) {
            result = SessionFileParser.parse(st.path(), in, parsed::add);
          }
        }
        drift.recordFile(result);
        parsed.forEach(drift::recordEntry);
        sources.add(new SourceFile(st.path(), parsed));
        rows.add(
            new IngestWriter.SourceFileState(
                st.path().toString(),
                st.sessionId(),
                st.agentId(),
                st.size(),
                st.mtime(),
                result.lastCompleteOffset(),
                st.headHash()));
        if (st.archive() != null) {
          // Read from the archive itself, which is already the copy.
          archived.put(st.path().toString(), st.archive().toString());
        } else if (archive != null) {
          // Before the ingest: a failed ingest then still leaves a copy, and the file is retried.
          String project = SessionDiscovery.projectOfFile(st.path());
          Path copy =
              s.project().equals(project)
                  ? archive.store(st.path(), st.sessionId(), st.agentId())
                  : archive.storeCopy(st.path(), st.sessionId(), st.agentId(), project);
          archived.put(st.path().toString(), copy.toString());
        }
        entries += result.entries();
        skipped += result.skipped().size();
      }
      Session session =
          SessionAssembler.assemble(s.sessionId(), sources, dbResolver(s.sessionId()));
      ExtractContext sessionCtx = runCtx;
      IngestWriter.CaptureFileState captureRow = null;
      if (capture != null) {
        CaptureReader.Result read = CaptureReader.parse(Files.readAllBytes(capture.path()));
        sessionCtx =
            runCtx.withCaptures(id -> id.equals(s.sessionId()) ? read.log() : CaptureLog.EMPTY);
        captureRow =
            new IngestWriter.CaptureFileState(
                capture.path().toString(),
                capture.size(),
                capture.mtime(),
                read.completeOffset(),
                capture.headHash());
      }
      if (archive != null) {
        archive.recordProject(s.sessionId(), s.project());
      }
      IngestWriter.PreparedSession write =
          new IngestWriter(db)
              .prepareStored(
                  session,
                  withoutCopies(session, known),
                  registry,
                  sessionCtx,
                  rows,
                  archived,
                  captureRow);
      return new Prepared(
          s.sessionId(), states.size(), entries, skipped, drift, write, null, dangling(session));
    } catch (IOException | RuntimeException | Error e) {
      // An Error such as StackOverflowError on one deeply nested session must not end the run.
      return new Prepared(
          s.sessionId(), states.size(), 0, 0, new DriftReport(), null, describe(e), List.of());
    }
  }

  /**
   * The session without the entries a resumed session copied from another known one, so that calls
   * and tokens are counted once, for the session that first wrote them.
   */
  private static Session withoutCopies(Session session, Set<String> known) {
    return session.keeping(
        se -> {
          String owner = se.entry().sessionId();
          return owner == null || owner.equals(session.id()) || !known.contains(owner);
        });
  }

  /** The parent uuids that lead out of a session whose parent is not known. */
  private static List<String> dangling(Session session) {
    if (session.parentSessionId() != null) {
      return List.of();
    }
    Set<String> present = new HashSet<>();
    session.entries().forEach(se -> present.add(se.entry().uuid()));
    return session.entries().stream()
        .map(se -> se.entry().parentUuid())
        .filter(p -> p != null && !present.contains(p))
        .toList();
  }

  private void resolveParents(Map<String, List<String>> orphans) {
    orphans.forEach(
        (sessionId, parents) -> {
          PredecessorResolver resolver = dbResolver(sessionId);
          String owner =
              parents.stream()
                  .map(resolver::sessionIdOf)
                  .filter(Objects::nonNull)
                  .findFirst()
                  .orElse(null);
          if (owner == null) {
            return;
          }
          db.inTransaction(
              c -> {
                try (PreparedStatement ps =
                    c.prepareStatement(
                        "UPDATE session SET is_resumed = TRUE, parent_session_id = ?"
                            + " WHERE session_id = ?")) {
                  ps.setString(1, owner);
                  ps.setString(2, sessionId);
                  return ps.executeUpdate();
                }
              });
        });
  }

  /** The sessions written by older extractors. */
  private Set<String> outdatedSessions() {
    Set<String> out = new HashSet<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT session_id FROM session WHERE extractor_version < ?")) {
      ps.setInt(1, IngestWriter.EXTRACTOR_VERSION);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(rs.getString(1));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session versions", e);
    }
    return out;
  }

  /** The {@code app_setting} that marks a rebuild in progress. */
  private static final String REBUILD_PENDING = "rebuild_pending";

  private boolean rebuildPending() {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_setting WHERE name = ?")) {
      ps.setString(1, REBUILD_PENDING);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read app_setting", e);
    }
  }

  private void setRebuildPending(boolean pending) {
    db.inTransaction(
        c -> {
          String sql =
              pending
                  ? "MERGE INTO app_setting (name, setting) KEY (name) VALUES (?, 'true')"
                  : "DELETE FROM app_setting WHERE name = ?";
          try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, REBUILD_PENDING);
            return ps.executeUpdate();
          }
        });
  }

  /** The exception and its causes: the outer message alone often does not say what went wrong. */
  private static String describe(Throwable e) {
    StringBuilder out = new StringBuilder();
    for (Throwable t = e; t != null && t != t.getCause(); t = t.getCause()) {
      String msg = t.getMessage();
      out.append(out.isEmpty() ? "" : "; caused by ").append(t.getClass().getSimpleName());
      if (msg != null) {
        out.append(": ").append(msg);
      }
    }
    return out.toString();
  }

  /** Finds the session that owns an entry uuid in the database, memoized per run. */
  PredecessorResolver dbResolver(String currentSessionId) {
    return new DbPredecessorResolver(db, currentSessionId);
  }

  /**
   * True when the session must be parsed again: a file is new or differs from its row, or a row of
   * the session has no file any more.
   */
  static boolean isDirty(SessionFiles s, List<FileState> states, Map<String, StoredFile> stored) {
    Set<String> present = new HashSet<>();
    for (FileState st : states) {
      String key = st.path().toString();
      present.add(key);
      StoredFile row = stored.get(key);
      if (row == null
          || row.size() != st.size()
          || !sameMillis(row.mtime(), st.mtime())
          || !Objects.equals(row.headHash(), st.headHash())) {
        return true;
      }
    }
    for (Map.Entry<String, StoredFile> e : stored.entrySet()) {
      if (s.sessionId().equals(e.getValue().sessionId()) && !present.contains(e.getKey())) {
        return true;
      }
    }
    return false;
  }

  /** True when the capture log of a session appeared, changed or went since it was indexed. */
  private static boolean captureChanged(FileState now, StoredFile row) {
    if (now == null || row == null) {
      return now != null || row != null;
    }
    return row.size() != now.size()
        || !sameMillis(row.mtime(), now.mtime())
        || !Objects.equals(row.headHash(), now.headHash());
  }

  /** Where ccsa-hook writes its capture logs: {@code capture/} of the ccsa home. */
  private Path captureDir() {
    return db.home().resolve("capture");
  }

  /** The {@code capture_file} rows by session id. */
  private Map<String, StoredFile> storedCaptures() {
    Map<String, StoredFile> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT session_id, size, mtime, head_hash FROM capture_file")) {
      while (rs.next()) {
        OffsetDateTime mt = rs.getObject(3, OffsetDateTime.class);
        m.put(
            rs.getString(1),
            new StoredFile(
                rs.getString(1),
                rs.getLong(2),
                mt == null ? null : mt.toInstant(),
                rs.getString(4)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read capture_file", e);
    }
    return m;
  }

  private static boolean sameMillis(Instant a, Instant b) {
    if (a == null || b == null) {
      return a == b;
    }
    return a.truncatedTo(ChronoUnit.MILLIS).equals(b.truncatedTo(ChronoUnit.MILLIS));
  }

  /** See {@link SessionDiscovery#discover}. */
  static List<SessionFiles> discover(Path configDir) throws IOException {
    return SessionDiscovery.discover(configDir);
  }

  /** The project directory name of each session id in {@code session_file} (first path wins). */
  Map<String, String> indexedProjects() {
    Map<String, String> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT path, session_id FROM session_file ORDER BY path")) {
      while (rs.next()) {
        String project = SessionDiscovery.projectOfFile(Path.of(rs.getString(1)));
        if (project != null) {
          m.putIfAbsent(rs.getString(2), project);
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session_file", e);
    }
    return m;
  }

  /** The agent id of a subagent file ({@code agent-<id>.jsonl}); null for a main file. */
  static String agentIdOf(Path file) {
    String fileName = file.getFileName().toString();
    String name = fileName.substring(0, fileName.length() - ".jsonl".length());
    String parent = file.getParent() == null ? "" : file.getParent().getFileName().toString();
    if (!parent.equals("subagents")) {
      return null;
    }
    return name.startsWith(AGENT_PREFIX) ? name.substring(AGENT_PREFIX.length()) : name;
  }

  /**
   * Reads the size, mtime and head hash of a file. When the live file does not exist and an archive
   * copy is given, those of the decompressed archive content are read instead, so they match what a
   * live file with the same bytes would give.
   */
  static FileState stat(Path file, String sessionId, String agentId, Path archive)
      throws IOException {
    return stat(file, sessionId, agentId, archive, null);
  }

  /** As {@link #stat}; an archive unchanged since its row was written is not decompressed. */
  private static FileState stat(
      Path file, String sessionId, String agentId, Path archive, StoredFile row)
      throws IOException {
    if (archive != null && !Files.isRegularFile(file)) {
      if (row != null && sameMillis(row.mtime(), Files.getLastModifiedTime(archive).toInstant())) {
        return new FileState(
            file, sessionId, agentId, row.size(), row.mtime(), row.headHash(), archive);
      }
      long size;
      try (InputStream in = Archive.open(archive)) {
        size = in.transferTo(OutputStream.nullOutputStream());
      }
      Instant mtime = Files.getLastModifiedTime(archive).toInstant();
      String head;
      try (InputStream in = Archive.open(archive)) {
        head = headHash(in, size);
      }
      return new FileState(file, sessionId, agentId, size, mtime, head, archive);
    }
    long size = Files.size(file);
    Instant mtime = Files.getLastModifiedTime(file).toInstant();
    return new FileState(file, sessionId, agentId, size, mtime, headHash(file, size), null);
  }

  /** SHA-256 (hex) of the first {@link #HEAD_HASH_BYTES} bytes of the file. */
  static String headHash(Path file, long size) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      return headHash(in, size);
    }
  }

  /**
   * SHA-256 (hex) of the first {@link #HEAD_HASH_BYTES} bytes of a stream of {@code size} bytes.
   */
  static String headHash(InputStream in, long size) throws IOException {
    int n = (int) Math.min(HEAD_HASH_BYTES, size);
    byte[] head = new byte[n];
    int read = 0;
    while (read < n) {
      int r = in.read(head, read, n - read);
      if (r < 0) {
        break;
      }
      read += r;
    }
    if (read < n) {
      head = Arrays.copyOf(head, read);
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(head));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  private Map<String, StoredFile> storedFiles() {
    Map<String, StoredFile> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT path, session_id, size, mtime, head_hash FROM session_file")) {
      while (rs.next()) {
        OffsetDateTime mt = rs.getObject(4, OffsetDateTime.class);
        m.put(
            rs.getString(1),
            new StoredFile(
                rs.getString(2),
                rs.getLong(3),
                mt == null ? null : mt.toInstant(),
                rs.getString(5)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session_file", e);
    }
    return m;
  }

  /** Deletes the indexed data (not the ingest_run history) in one transaction on the writer. */
  private void clearData() {
    db.inTransaction(
        c -> {
          try (Statement st = c.createStatement()) {
            for (String table : REBUILD_DELETE_ORDER) {
              st.executeUpdate("DELETE FROM " + table);
            }
          }
          return null;
        });
  }

  private long recordRun(
      Instant startedAt,
      int files,
      long entries,
      long skipped,
      int driftCount,
      long durationMs,
      DriftReport drift,
      Path configDir) {
    String driftJson = drift.renderJson(configDir);
    return db.write(
        () -> {
          String sql =
              "INSERT INTO ingest_run (started, finished, files, entries, skipped_lines,"
                  + " drift_count, duration_ms, drift_report) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setObject(1, OffsetDateTime.ofInstant(startedAt, ZoneOffset.UTC));
            ps.setObject(2, OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC));
            ps.setInt(3, files);
            ps.setLong(4, entries);
            ps.setLong(5, skipped);
            ps.setInt(6, driftCount);
            ps.setLong(7, durationMs);
            ps.setString(8, driftJson);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
              return keys.next() ? keys.getLong(1) : -1L;
            }
          }
        });
  }

  /** Number of findings in the report, over all versions. */
  static int driftCount(DriftReport drift) {
    return drift.byVersion().values().stream().mapToInt(Map::size).sum();
  }
}
