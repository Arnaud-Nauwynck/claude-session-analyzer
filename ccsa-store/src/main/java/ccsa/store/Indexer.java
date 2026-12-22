package ccsa.store;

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
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Incremental indexing of the local Claude Code sessions into the database (PRD "Ingest pipeline").
 *
 * <p>Steps of {@link #index}:
 *
 * <ol>
 *   <li><b>Discover</b>: {@code projects/<enc>/<sessionId>.jsonl} and {@code
 *       projects/<enc>/<sessionId>/subagents/agent-<agentId>.jsonl}. Only files are read; nothing
 *       under the config directory is written.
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

  /** Suffix of the archive copies (see {@link Archive}). */
  private static final String ARCHIVE_SUFFIX = ".jsonl.zst";

  /** Name of the subagent directory under a session directory. */
  private static final String SUBAGENTS = "subagents";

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
          "path_closure",
          "path",
          "error_event",
          "file_event",
          "bash_cmd",
          "prompt",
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
   * Indexes every local session under {@code configDir}.
   *
   * @param configDir the Claude config directory (holds {@code projects/})
   * @param rebuild when true, the session data tables are cleared first, so everything is re-read
   * @param progress receives one line per indexed or failed session; may be a no-op
   */
  public Report index(Path configDir, boolean rebuild, Consumer<String> progress)
      throws IOException {
    Objects.requireNonNull(progress, "progress");
    long started = System.nanoTime();
    Instant startedAt = Instant.now();
    // Archived sessions can only be found on a rebuild: the rows that name their project are
    // cleared with the other data, so they are read first.
    boolean useArchive = rebuild && archive != null;
    Map<String, String> projectOf = useArchive ? indexedProjects() : Map.of();
    if (rebuild) {
      clearData();
      progress.accept("rebuild: cleared the indexed data");
    }
    // Built-in patterns are idempotent to seed; ingest classifies against the stored patterns.
    PatternStore.seedBuiltins(db);
    // The stored file rules apply to every session, as after a re-match of each of them.
    ExtractContext runCtx = FileRuleStore.withStoredRules(db, ctx);
    List<SessionFiles> sessions = discover(configDir);
    if (useArchive) {
      sessions = withArchived(configDir, sessions, projectOf);
    }
    Map<String, StoredFile> stored = storedFiles();

    List<SessionFiles> dirty = new ArrayList<>();
    int unchanged = 0;
    int files = 0;
    List<String> errors = new ArrayList<>();
    Map<String, List<FileState>> statesOfDirty = new HashMap<>();
    for (SessionFiles s : sessions) {
      List<FileState> states = new ArrayList<>();
      try {
        for (Path p : s.allFiles()) {
          states.add(stat(p, s.sessionId(), agentIdOf(p), s.archives().get(p)));
        }
      } catch (IOException | RuntimeException e) {
        // An unreadable file fails only its own session; the others are still indexed.
        String error = s.sessionId() + ": " + describe(e);
        errors.add(error);
        progress.accept("failed " + error);
        continue;
      }
      files += states.size();
      if (isDirty(s, states, stored)) {
        dirty.add(s);
        statesOfDirty.put(s.sessionId(), states);
      } else {
        unchanged++;
      }
    }

    List<SessionOutcome> outcomes = new ArrayList<>();
    Semaphore permits = new Semaphore(parallelism);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<SessionOutcome>> futures = new ArrayList<>();
      for (SessionFiles s : dirty) {
        List<FileState> states = statesOfDirty.get(s.sessionId());
        futures.add(
            pool.submit(
                () -> {
                  permits.acquire();
                  try {
                    return indexSession(s, states, runCtx);
                  } finally {
                    permits.release();
                  }
                }));
      }
      for (Future<SessionOutcome> f : futures) {
        outcomes.add(await(f));
      }
    }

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

  /** Sets {@code session_file.archived_path} for each source path (path to archive path). */
  private void recordArchivedPaths(Map<String, String> archivedByPath) {
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement("UPDATE session_file SET archived_path = ? WHERE path = ?")) {
            for (Map.Entry<String, String> e : archivedByPath.entrySet()) {
              ps.setString(1, e.getValue());
              ps.setString(2, e.getKey());
              ps.addBatch();
            }
            ps.executeBatch();
          }
          return null;
        });
  }

  private static SessionOutcome await(Future<SessionOutcome> f) throws IOException {
    try {
      return f.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while indexing", e);
    } catch (ExecutionException e) {
      throw new IOException("indexing task failed", e.getCause());
    }
  }

  /** Parses, assembles and writes one session. Failures are returned, not thrown. */
  private SessionOutcome indexSession(
      SessionFiles s, List<FileState> states, ExtractContext runCtx) {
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
          Path copy = archive.store(st.path(), st.sessionId(), st.agentId());
          archived.put(st.path().toString(), copy.toString());
        }
        entries += result.entries();
        skipped += result.skipped().size();
      }
      Session session =
          SessionAssembler.assemble(s.sessionId(), sources, dbResolver(s.sessionId()));
      new IngestWriter(db).ingestWithStoredPatterns(session, registry, runCtx, rows);
      if (!archived.isEmpty()) {
        recordArchivedPaths(archived);
      }
      return new SessionOutcome(s.sessionId(), states.size(), entries, skipped, drift, null);
    } catch (IOException | RuntimeException e) {
      return new SessionOutcome(s.sessionId(), states.size(), 0, 0, new DriftReport(), describe(e));
    }
  }

  private static String describe(Throwable e) {
    String msg = e.getMessage();
    return e.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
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

  private static boolean sameMillis(Instant a, Instant b) {
    if (a == null || b == null) {
      return a == b;
    }
    return a.truncatedTo(ChronoUnit.MILLIS).equals(b.truncatedTo(ChronoUnit.MILLIS));
  }

  /** Lists the main files and their subagent files under {@code configDir/projects}. */
  static List<SessionFiles> discover(Path configDir) throws IOException {
    Path projects = configDir.resolve("projects");
    if (!Files.isDirectory(projects)) {
      return List.of();
    }
    List<SessionFiles> out = new ArrayList<>();
    for (Path projectDir : listSorted(projects, Files::isDirectory)) {
      String project = projectDir.getFileName().toString();
      for (Path main : listSorted(projectDir, Indexer::isJsonlFile)) {
        String sessionId = stripJsonl(main.getFileName().toString());
        Path subDir = projectDir.resolve(sessionId).resolve("subagents");
        List<Path> subs =
            Files.isDirectory(subDir) ? listSorted(subDir, Indexer::isJsonlFile) : List.of();
        out.add(new SessionFiles(sessionId, project, main, subs, Map.of()));
      }
    }
    return out;
  }

  /**
   * Adds the archived sessions that are missing from {@code live}: a main file or subagent file
   * found only under {@code archive.root()} is read from its archive copy. A session on disk keeps
   * its live files, and only the archived files it lacks are added. A session is archived-only when
   * its main archive exists and it is not on disk; subagent archives without a main are ignored.
   *
   * @param projectOf the project directory name of each indexed session id, from before the rebuild
   */
  List<SessionFiles> withArchived(
      Path configDir, List<SessionFiles> live, Map<String, String> projectOf) throws IOException {
    Map<String, SessionFiles> bySession = new LinkedHashMap<>();
    for (SessionFiles s : live) {
      bySession.put(s.sessionId(), s);
    }
    Path root = archive.root();
    if (Files.isDirectory(root)) {
      for (Path archivedMain : listSorted(root, Indexer::isArchiveFile)) {
        String sessionId = stripSuffix(archivedMain.getFileName().toString(), ARCHIVE_SUFFIX);
        SessionFiles known = bySession.get(sessionId);
        String project =
            known != null ? known.project() : projectOf.getOrDefault(sessionId, ARCHIVED_PROJECT);
        Path projectDir = configDir.resolve("projects").resolve(project);
        Path liveMain = projectDir.resolve(sessionId + ".jsonl");
        Path main = known != null ? known.main() : liveMain;
        List<Path> subs = known != null ? new ArrayList<>(known.subagents()) : new ArrayList<>();
        Map<Path, Path> archives =
            known != null ? new HashMap<>(known.archives()) : new HashMap<>();
        if (known == null) {
          archives.put(liveMain, archivedMain);
        }
        Path archivedSubDir = root.resolve(sessionId).resolve(SUBAGENTS);
        if (Files.isDirectory(archivedSubDir)) {
          for (Path archivedSub : listSorted(archivedSubDir, Indexer::isArchiveFile)) {
            String agentId = stripSuffix(archivedSub.getFileName().toString(), ARCHIVE_SUFFIX);
            Path liveSub =
                projectDir
                    .resolve(sessionId)
                    .resolve("subagents")
                    .resolve(AGENT_PREFIX + agentId + ".jsonl");
            if (!subs.contains(liveSub)) {
              subs.add(liveSub);
              archives.put(liveSub, archivedSub);
            }
          }
        }
        subs.sort(null);
        bySession.put(
            sessionId, new SessionFiles(sessionId, project, main, List.copyOf(subs), archives));
      }
    }
    return new ArrayList<>(bySession.values());
  }

  /** The project directory name of each session id in {@code session_file} (first row wins). */
  Map<String, String> indexedProjects() {
    Map<String, String> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT path, session_id FROM session_file")) {
      while (rs.next()) {
        // Main file: projects/<project>/<sessionId>.jsonl; subagent file:
        // projects/<project>/<sessionId>/subagents/<file>.
        Path dir = Path.of(rs.getString(1)).getParent();
        if (dir != null && SUBAGENTS.equals(String.valueOf(dir.getFileName()))) {
          dir = dir.getParent() == null ? null : dir.getParent().getParent();
        }
        if (dir != null && dir.getFileName() != null) {
          m.putIfAbsent(rs.getString(2), dir.getFileName().toString());
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session_file", e);
    }
    return m;
  }

  private static boolean isArchiveFile(Path p) {
    return Files.isRegularFile(p) && p.getFileName().toString().endsWith(ARCHIVE_SUFFIX);
  }

  private static String stripSuffix(String name, String suffix) {
    return name.substring(0, name.length() - suffix.length());
  }

  private static List<Path> listSorted(Path dir, Predicate<Path> keep) throws IOException {
    try (Stream<Path> s = Files.list(dir)) {
      return s.filter(keep).sorted().toList();
    }
  }

  private static boolean isJsonlFile(Path p) {
    return Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jsonl");
  }

  private static String stripJsonl(String name) {
    return name.substring(0, name.length() - ".jsonl".length());
  }

  /** The agent id of a subagent file ({@code agent-<id>.jsonl}); null for a main file. */
  static String agentIdOf(Path file) {
    String name = stripJsonl(file.getFileName().toString());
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
    if (archive != null && !Files.isRegularFile(file)) {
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
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
              for (String table : REBUILD_DELETE_ORDER) {
                st.executeUpdate("DELETE FROM " + table);
              }
              c.commit();
            } catch (SQLException | RuntimeException e) {
              c.rollback();
              throw e;
            } finally {
              c.setAutoCommit(auto);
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
