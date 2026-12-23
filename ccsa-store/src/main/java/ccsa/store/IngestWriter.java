package ccsa.store;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.AssistantTextRow;
import ccsa.core.extract.AssistantTexts;
import ccsa.core.extract.AssistantTurnRow;
import ccsa.core.extract.BashCallRow;
import ccsa.core.extract.BashSideEffectRow;
import ccsa.core.extract.ErrorEventRow;
import ccsa.core.extract.Extractor;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.PlanFile;
import ccsa.core.extract.PlanRow;
import ccsa.core.extract.PromptRow;
import ccsa.core.extract.SessionSummaryRow;
import ccsa.core.extract.SubagentRow;
import ccsa.core.extract.TaskEventRow;
import ccsa.core.extract.ToolCallRow;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternSet;
import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.RowSchema;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single DB writer for assembled sessions. For one session it runs ONE transaction on the
 * writer thread of {@link Database}: it deletes the session's rows from every extract table, then
 * inserts the new rows in JDBC batches of {@link #BATCH_SIZE}, and upserts the project and the
 * session file offsets. Ingesting the same session twice therefore leaves the same table contents
 * (identity columns aside, which get new values).
 *
 * <p>Extracts are computed on the calling thread, before the write is queued, so the writer thread
 * only does I/O. Extract rows are mapped to columns generically from their record components (see
 * {@link RowSchema}); the table of each row type is in {@link #TABLE_OF_ROW}. Extracts without a
 * table here (E04, E05 are folded into file_event) and tables without an extractor mapped to them
 * (compaction) are skipped. Path tables are written by the E18 path store, not here.
 */
public final class IngestWriter {

  /** JDBC batch size for inserts. */
  public static final int BATCH_SIZE = 1000;

  /**
   * The version of the extracts this code writes, stored per session. Raise it whenever an
   * extractor, or what is stored of it, changes: the next index then reads the older sessions
   * again.
   */
  public static final int EXTRACTOR_VERSION = 1;

  /** Extract row type to the table that stores its rows, in insert order (parents first). */
  static final Map<Class<? extends Record>, String> TABLE_OF_ROW = tableOfRow();

  /** Tables deleted for a session, children before parents. */
  private static final List<String> DELETE_ORDER =
      List.of(
          "error_event",
          "task_event",
          "plan",
          "file_event",
          "bash_side_effect",
          "bash_cmd",
          "prompt",
          "tool_call",
          "assistant_turn",
          "assistant_text",
          "agent",
          "session");

  private static final Map<Class<?>, Map<String, Method>> ACCESSORS = new ConcurrentHashMap<>();

  private final Database db;

  public IngestWriter(Database db) {
    this.db = db;
  }

  private static Map<Class<? extends Record>, String> tableOfRow() {
    Map<Class<? extends Record>, String> m = new LinkedHashMap<>();
    m.put(SessionSummaryRow.class, "session");
    m.put(AssistantTurnRow.class, "assistant_turn");
    m.put(ToolCallRow.class, "tool_call");
    m.put(BashCallRow.class, "bash_cmd");
    m.put(PromptRow.class, "prompt");
    m.put(ErrorEventRow.class, "error_event");
    m.put(FileEventRow.class, "file_event");
    m.put(BashSideEffectRow.class, "bash_side_effect");
    m.put(TaskEventRow.class, "task_event");
    m.put(SubagentRow.class, "agent");
    m.put(PlanRow.class, "plan");
    m.put(AssistantTextRow.class, "assistant_text");
    return m;
  }

  /** The state of one source JSONL file, upserted into {@code session_file}. */
  public record SourceFileState(
      String path,
      String sessionId,
      String agentId,
      long size,
      Instant mtime,
      long lastOffset,
      String headHash) {}

  /**
   * Rows written per table, and the number of files and agents of the session.
   *
   * @param sessionId the session written
   * @param rowsByTable the rows inserted per table name
   * @param agents the agent rows inserted
   * @param sessionFiles the session_file rows upserted
   */
  public record IngestStats(
      String sessionId, Map<String, Integer> rowsByTable, int agents, int sessionFiles) {

    /** Total rows inserted into extract tables. */
    public int totalRows() {
      return rowsByTable.values().stream().mapToInt(Integer::intValue).sum();
    }
  }

  /**
   * Computes every extract of {@code session} and replaces the session's rows in the database.
   *
   * @param session the assembled session
   * @param registry the extractors to run
   * @param ctx the extract context
   * @param files the source files of the session, may be empty
   * @return the number of rows written per table
   */
  public IngestStats ingest(
      Session session,
      ExtractorRegistry registry,
      ExtractContext ctx,
      List<SourceFileState> files) {
    return ingest(session, registry, ctx, files, PatternSet.EMPTY);
  }

  /**
   * As {@link #ingest(Session, ExtractorRegistry, ExtractContext, List)}, and also classifies the
   * tool calls of the session with {@code patterns} into {@code tool_call_match}, then refreshes
   * {@code pattern_stat_day} for the projects and days the session touches.
   */
  public IngestStats ingest(
      Session session,
      ExtractorRegistry registry,
      ExtractContext ctx,
      List<SourceFileState> files,
      PatternSet patterns) {
    PreparedSession p =
        new PreparedSession(
            session, extractRows(session, registry, ctx), files, patterns, false, false, Map.of());
    return writeBatch(List.of(p)).get(0);
  }

  /** What was read of the hook capture log of a session, stored in {@code capture_file}. */
  public record CaptureFileState(
      String path, long size, Instant mtime, long lastOffset, String headHash) {}

  /**
   * A session whose extracts are computed, waiting for {@link #writeBatch}.
   *
   * @param archivedPaths live path to archive copy, recorded in {@code session_file}
   * @param capture the capture log read for the session, or null when it has none
   */
  public record PreparedSession(
      Session session,
      Map<String, List<Map<String, Object>>> rows,
      List<SourceFileState> files,
      PatternSet patterns,
      boolean withStored,
      boolean deferDirStats,
      Map<String, String> archivedPaths,
      CaptureFileState capture) {

    public PreparedSession {
      archivedPaths = Map.copyOf(archivedPaths);
    }

    /** A session without a capture log. */
    public PreparedSession(
        Session session,
        Map<String, List<Map<String, Object>>> rows,
        List<SourceFileState> files,
        PatternSet patterns,
        boolean withStored,
        boolean deferDirStats,
        Map<String, String> archivedPaths) {
      this(session, rows, files, patterns, withStored, deferDirStats, archivedPaths, null);
    }
  }

  /**
   * Computes the extracts of {@code session} for the stored patterns, without touching the
   * database. Pass the result to {@link #writeBatch}. The write classifies with every enabled
   * pattern of the {@code pattern} table, which holds the built-in ones and those created through
   * the API; they are read in the write transaction and never written back.
   *
   * <p>{@code dir_stat} is not refreshed: the stale paths are recorded in {@code dir_dirty}, and
   * the caller runs {@link #refreshDirtyDirStats} after its last session.
   */
  public PreparedSession prepareStored(
      Session session,
      Session own,
      ExtractorRegistry registry,
      ExtractContext ctx,
      List<SourceFileState> files,
      Map<String, String> archivedPaths,
      CaptureFileState capture) {
    return new PreparedSession(
        session,
        ownRows(session, own, registry, ctx),
        files,
        ctx.patterns(),
        true,
        true,
        archivedPaths,
        capture);
  }

  /**
   * Writes several prepared sessions in ONE transaction on the writer thread. The batch is
   * all-or-nothing: a killed process or a failure leaves none of its sessions written, so their
   * {@code session_file} rows stay as they were and the next run indexes them again. Path ids are
   * cached across the sessions of the batch.
   *
   * @throws RuntimeException when the transaction fails; it is rolled back
   */
  public List<IngestStats> writeBatch(List<PreparedSession> batch) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
              Map<Long, PathStore> paths = new HashMap<>();
              List<IngestStats> stats = new ArrayList<>(batch.size());
              for (PreparedSession p : batch) {
                stats.add(writeOne(c, p, paths));
              }
              c.commit();
              return stats;
            } catch (SQLException | RuntimeException e) {
              c.rollback();
              throw e;
            } finally {
              c.setAutoCommit(autoCommit);
            }
          }
        });
  }

  /**
   * Recomputes {@code dir_stat} for the paths recorded in {@code dir_dirty}, including those left
   * by an earlier run that did not finish, and clears the record, in one transaction.
   */
  void refreshDirtyDirStats() {
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
              List<Long> dirty = new ArrayList<>();
              try (ResultSet rs = st.executeQuery("SELECT path_id FROM dir_dirty")) {
                while (rs.next()) {
                  dirty.add(rs.getLong(1));
                }
              }
              long paths;
              try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM path")) {
                rs.next();
                paths = rs.getLong(1);
              }
              // Each chunk of a partial refresh reads much of file_event, so when a large part of
              // the tree is stale, as on a first index, one pass over everything is cheaper.
              if (dirty.size() > paths / 10) {
                PathStore.refreshAllDirStats(c);
              } else {
                PathStore.refreshDirStats(c, dirty);
              }
              st.executeUpdate("DELETE FROM dir_dirty");
              c.commit();
            } catch (SQLException | RuntimeException e) {
              c.rollback();
              throw e;
            } finally {
              c.setAutoCommit(autoCommit);
            }
          }
          return null;
        });
  }

  private static void markDirsDirty(Connection c, Set<Long> pathIds) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("MERGE INTO dir_dirty (path_id) KEY (path_id) VALUES (?)")) {
      for (long pathId : pathIds) {
        ps.setLong(1, pathId);
        ps.addBatch();
      }
      ps.executeBatch();
    }
  }

  /**
   * The rows of {@code own}, the part of {@code session} it wrote itself (the whole of it unless it
   * was resumed with copied entries). The session row keeps the title of the whole conversation.
   */
  private static Map<String, List<Map<String, Object>>> ownRows(
      Session session, Session own, ExtractorRegistry registry, ExtractContext ctx) {
    if (own.entries().size() == session.entries().size() || own.entries().isEmpty()) {
      return extractRows(session, registry, ctx);
    }
    Map<String, List<Map<String, Object>>> rows = extractRows(own, registry, ctx);
    for (Extractor<?> extractor : registry.all()) {
      if (extractor.rowType() == SessionSummaryRow.class) {
        extractor
            .extract(session, ctx)
            .forEach(
                whole ->
                    rows.get("session")
                        .forEach(row -> row.put("title", valuesOf(whole).get("title"))));
      }
    }
    return rows;
  }

  /** Runs every extractor that has a table and returns the column values of its rows by table. */
  static Map<String, List<Map<String, Object>>> extractRows(
      Session session, ExtractorRegistry registry, ExtractContext ctx) {
    Map<String, List<Map<String, Object>>> byTable = new LinkedHashMap<>();
    for (Extractor<?> extractor : registry.all()) {
      String table = TABLE_OF_ROW.get(extractor.rowType());
      if (table == null) {
        continue;
      }
      List<Map<String, Object>> list = byTable.computeIfAbsent(table, t -> new ArrayList<>());
      extractor.extract(session, ctx).forEach(row -> list.add(valuesOf(row)));
    }
    // Not an extract of the registry: only the full-text search (E16) reads it.
    byTable.put(
        "assistant_text", AssistantTexts.of(session).stream().map(IngestWriter::valuesOf).toList());
    attachPlanFiles(byTable.getOrDefault("plan", List.of()), ctx.planFiles());
    attachCallCwd(byTable.getOrDefault("tool_call", List.of()), session);
    return byTable;
  }

  /** {@code tool_call.cwd} is not part of the E03 row: only the file rule re-match reads it. */
  private static void attachCallCwd(List<Map<String, Object>> rows, Session session) {
    Map<String, String> cwdByCall = new HashMap<>();
    for (ToolCall call : ToolCalls.pair(session)) {
      if (call.cwd() != null) {
        cwdByCall.put(call.toolUseId(), call.cwd());
      }
    }
    for (Map<String, Object> row : rows) {
      row.put("cwd", cwdByCall.get((String) row.get("tool_use_id")));
    }
  }

  /** Not a column of {@code plan}: the matched file, on its way to {@code plan_file_archive}. */
  private static final String PLAN_FILE_KEY = "matched_plan_file";

  private static void attachPlanFiles(List<Map<String, Object>> plans, List<PlanFile> files) {
    for (Map<String, Object> row : plans) {
      Object path = row.get("plan_file");
      for (PlanFile file : files) {
        if (file.path().equals(path)) {
          row.put(PLAN_FILE_KEY, file);
          break;
        }
      }
    }
  }

  /**
   * Archives the matched plan files of the session and returns the rows to insert into {@code
   * plan}. A call keeps the first content archived for it: a later read of the file may hold a
   * newer plan. A call whose file is gone gets its {@code plan_file} back from the archive. The
   * given rows are not changed, since a failed batch writes them again.
   */
  private static List<Map<String, Object>> archivePlanFiles(
      Connection c, String sessionId, List<Map<String, Object>> plans) throws SQLException {
    List<Map<String, Object>> out = new ArrayList<>(plans.size());
    try (PreparedStatement find =
            c.prepareStatement(
                "SELECT plan_file FROM plan_file_archive"
                    + " WHERE session_id = ? AND tool_use_id = ?");
        PreparedStatement insert =
            c.prepareStatement(
                "INSERT INTO plan_file_archive"
                    + " (session_id, tool_use_id, plan_file, mtime, content)"
                    + " VALUES (?, ?, ?, ?, ?)")) {
      for (Map<String, Object> plan : plans) {
        Map<String, Object> row = new LinkedHashMap<>(plan);
        PlanFile file = (PlanFile) row.remove(PLAN_FILE_KEY);
        out.add(row);
        String toolUseId = (String) row.get("tool_use_id");
        if (toolUseId == null) {
          continue;
        }
        find.setString(1, sessionId);
        find.setString(2, toolUseId);
        try (ResultSet rs = find.executeQuery()) {
          if (rs.next()) {
            row.put("plan_file", rs.getString(1));
            continue;
          }
        }
        if (file != null) {
          insert.setString(1, sessionId);
          insert.setString(2, toolUseId);
          insert.setString(3, file.path());
          bind(insert, 4, file.mtime(), c);
          insert.setString(5, file.content());
          insert.executeUpdate();
        }
      }
    }
    return out;
  }

  /** Writes one prepared session inside the transaction of {@code c}; it does not commit. */
  private static IngestStats writeOne(Connection c, PreparedSession p, Map<Long, PathStore> paths)
      throws SQLException {
    Session session = p.session();
    Map<String, List<Map<String, Object>>> rows = p.rows();
    Map<String, Integer> counts = new LinkedHashMap<>();
    String sessionId = session.id();
    // The ancestors of the old file events: their dir_stat rows change when the session goes.
    Set<Long> affectedAncestors = new LinkedHashSet<>(PathStore.ancestorsOfSession(c, sessionId));
    // The project days of the old tool calls: their pattern statistics change when they go.
    Map<Long, Set<LocalDate>> statDays = PatternStore.statDaysOf(c, sessionId);
    deleteSession(c, sessionId);
    List<Map<String, Object>> sessionRows = rows.getOrDefault("session", List.of());
    long projectId = upsertProject(c, session, sessionRows);
    for (Map<String, Object> row : sessionRows) {
      row.put("project_id", projectId);
      row.put("extractor_version", EXTRACTOR_VERSION);
    }
    Set<Long> touchedPaths =
        assignPaths(c, projectId, rows.getOrDefault("file_event", List.of()), paths);
    // The session row first: every child table references it.
    counts.put("session", insertRows(c, "session", sessionRows));
    for (String table : TABLE_OF_ROW.values().stream().distinct().toList()) {
      if (!table.equals("session")) {
        List<Map<String, Object>> list = rows.getOrDefault(table, List.of());
        if (table.equals("plan")) {
          list = archivePlanFiles(c, sessionId, list);
        }
        counts.put(table, insertRows(c, table, list));
      }
    }
    insertToolCallSequence(c, sessionId);
    List<Map<String, Object>> toolCalls = rows.getOrDefault("tool_call", List.of());
    PatternSet patterns = p.patterns();
    Map<String, Long> patternIds =
        patterns.definitions().isEmpty()
            ? Map.of()
            : PatternStore.seedPatterns(c, patterns.definitions());
    PatternSet classifier = patterns;
    if (p.withStored()) {
      // The table holds the synced definitions too, so it is the whole set from here on.
      List<PatternCatalog.Stored> stored = PatternCatalog.listEnabled(c);
      classifier =
          PatternCompiler.compile(
              stored.stream().map(PatternCatalog.Stored::def).toList(),
              PatternCatalog.matchMode(c).orElse(patterns.mode()));
      patternIds = new HashMap<>();
      for (PatternCatalog.Stored s : stored) {
        patternIds.put(s.def().name(), s.id());
      }
    }
    counts.put(
        "tool_call_match",
        PatternStore.writeMatches(c, sessionId, toolCalls, classifier, patternIds));
    PatternStore.mergeDays(statDays, PatternStore.statDaysOf(c, sessionId));
    PatternStore.refreshStatsForDays(c, statDays);
    affectedAncestors.addAll(PathStore.ancestorsOf(c, touchedPaths));
    if (p.deferDirStats()) {
      markDirsDirty(c, affectedAncestors);
    } else {
      PathStore.refreshDirStats(c, affectedAncestors);
    }
    deleteStaleSessionFiles(c, sessionId, p.files());
    int sessionFiles = upsertSessionFiles(c, p.files());
    updateArchivedPaths(c, p.archivedPaths());
    replaceCaptureFile(c, sessionId, p.capture());
    return new IngestStats(sessionId, counts, counts.getOrDefault("agent", 0), sessionFiles);
  }

  private static void replaceCaptureFile(Connection c, String sessionId, CaptureFileState capture)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("DELETE FROM capture_file WHERE session_id = ?")) {
      ps.setString(1, sessionId);
      ps.executeUpdate();
    }
    if (capture == null) {
      return;
    }
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO capture_file (session_id, path, size, mtime, last_offset, head_hash)"
                + " VALUES (?, ?, ?, ?, ?, ?)")) {
      ps.setString(1, sessionId);
      ps.setString(2, capture.path());
      ps.setLong(3, capture.size());
      bind(ps, 4, capture.mtime(), c);
      ps.setLong(5, capture.lastOffset());
      ps.setString(6, capture.headHash());
      ps.executeUpdate();
    }
  }

  /** Sets {@code session_file.archived_path} for each live path of the session files. */
  private static void updateArchivedPaths(Connection c, Map<String, String> archivedByPath)
      throws SQLException {
    if (archivedByPath.isEmpty()) {
      return;
    }
    try (PreparedStatement ps =
        c.prepareStatement("UPDATE session_file SET archived_path = ? WHERE path = ?")) {
      for (Map.Entry<String, String> e : archivedByPath.entrySet()) {
        ps.setString(1, e.getValue());
        ps.setString(2, e.getKey());
        ps.addBatch();
      }
      ps.executeBatch();
    }
  }

  private static void deleteSession(Connection c, String sessionId) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "DELETE FROM tool_call_match WHERE tool_call_id IN"
                + " (SELECT id FROM tool_call WHERE session_id = ?)")) {
      ps.setString(1, sessionId);
      ps.executeUpdate();
    }
    for (String table : DELETE_ORDER) {
      try (PreparedStatement ps =
          c.prepareStatement("DELETE FROM " + table + " WHERE session_id = ?")) {
        ps.setString(1, sessionId);
        ps.executeUpdate();
      }
    }
  }

  /**
   * Fills {@code tool_call_sequence} for the calls of one session, once its turns and calls are in.
   * The rows of the replaced calls went with them (ON DELETE CASCADE).
   */
  private static void insertToolCallSequence(Connection c, String sessionId) throws SQLException {
    String turnsOfCall =
        " FROM assistant_turn a"
            + " WHERE a.session_id = t.session_id AND a.message_id = t.assistant_message_id";
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO tool_call_sequence (tool_call_id, seq, token_share, model)"
                + " SELECT t.id,"
                + " ROW_NUMBER() OVER (PARTITION BY t.agent_id ORDER BY t.ts, t.id),"
                + " CAST((SELECT MAX(a.output_tokens)"
                + turnsOfCall
                + ") AS DOUBLE PRECISION)"
                + " / COUNT(*) OVER (PARTITION BY t.assistant_message_id),"
                + " (SELECT MAX(a.model)"
                + turnsOfCall
                + ") FROM tool_call t WHERE t.session_id = ?")) {
      ps.setString(1, sessionId);
      ps.executeUpdate();
    }
  }

  /** Upserts the project of the session and returns its id. */
  private static long upsertProject(
      Connection c, Session session, List<Map<String, Object>> sessionRows) throws SQLException {
    String cwd = session.cwd();
    String repoRoot = sessionRows.isEmpty() ? null : (String) sessionRows.get(0).get("repo_root");
    String encoded = session.project() == null ? "" : session.project();
    try (PreparedStatement ps =
        c.prepareStatement(
            "MERGE INTO project (encoded_dir, cwd, repo_root, display_name)"
                + " KEY (encoded_dir) VALUES (?, ?, ?, ?)")) {
      ps.setString(1, encoded);
      ps.setString(2, cwd);
      ps.setString(3, repoRoot);
      ps.setString(4, session.displayName());
      ps.executeUpdate();
    }
    try (PreparedStatement ps =
        c.prepareStatement("SELECT id FROM project WHERE encoded_dir = ?")) {
      ps.setString(1, encoded);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  /**
   * Resolves the path of every file event (creating path rows as needed) and stores its id in the
   * row. Returns the distinct path ids touched.
   */
  private static Set<Long> assignPaths(
      Connection c,
      long projectId,
      List<Map<String, Object>> fileEvents,
      Map<Long, PathStore> pathStores)
      throws SQLException {
    // One store per project and transaction, so the ids resolved for one session serve the next.
    PathStore store = pathStores.get(projectId);
    if (store == null) {
      store = new PathStore(c, projectId);
      pathStores.put(projectId, store);
    }
    Set<Long> touched = new LinkedHashSet<>();
    for (Map<String, Object> row : fileEvents) {
      String relPath =
          PathStore.relPathOf((String) row.get("repo_rel_path"), (String) row.get("abs_path"));
      long pathId = store.pathId(relPath, false);
      row.put("path_id", pathId);
      touched.add(pathId);
    }
    return touched;
  }

  /** Removes the rows of files the session no longer has, which would keep it dirty for ever. */
  private static void deleteStaleSessionFiles(
      Connection c, String sessionId, List<SourceFileState> files) throws SQLException {
    if (files.isEmpty()) {
      return;
    }
    String sql =
        "DELETE FROM session_file WHERE session_id = ? AND path NOT IN ("
            + "?, ".repeat(files.size() - 1)
            + "?)";
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      int i = 1;
      ps.setString(i++, sessionId);
      for (SourceFileState f : files) {
        ps.setString(i++, f.path());
      }
      ps.executeUpdate();
    }
  }

  private static int upsertSessionFiles(Connection c, List<SourceFileState> files)
      throws SQLException {
    if (files.isEmpty()) {
      return 0;
    }
    String sql =
        "MERGE INTO session_file (path, session_id, agent_id, size, mtime, last_offset, head_hash)"
            + " KEY (path) VALUES (?, ?, ?, ?, ?, ?, ?)";
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (SourceFileState f : files) {
        bind(ps, 1, f.path(), c);
        bind(ps, 2, f.sessionId(), c);
        bind(ps, 3, f.agentId(), c);
        bind(ps, 4, f.size(), c);
        bind(ps, 5, f.mtime(), c);
        bind(ps, 6, f.lastOffset(), c);
        bind(ps, 7, f.headHash(), c);
        ps.addBatch();
      }
      ps.executeBatch();
    }
    return files.size();
  }

  /** Inserts rows into {@code table} with JDBC batches; returns the number of rows. */
  static int insertRows(Connection c, String table, List<Map<String, Object>> rows)
      throws SQLException {
    if (rows.isEmpty()) {
      return 0;
    }
    List<String> columns = new ArrayList<>(rows.get(0).keySet());
    String sql =
        "INSERT INTO "
            + table
            + " ("
            + String.join(", ", columns.stream().map(IngestWriter::identifier).toList())
            + ") VALUES ("
            + "?, ".repeat(columns.size() - 1)
            + "?)";
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      int n = 0;
      for (Map<String, Object> row : rows) {
        int i = 1;
        for (String col : columns) {
          bind(ps, i++, row.get(col), c);
        }
        ps.addBatch();
        n++;
        if (n % BATCH_SIZE == 0) {
          ps.executeBatch();
        }
      }
      ps.executeBatch();
      return n;
    }
  }

  /** Quotes the one column name that is an SQL keyword; the DDL quotes it too. */
  static String identifier(String column) {
    return column.equals("end") ? "\"end\"" : column;
  }

  /** The column values of one extract row, keyed by snake_case column name, in column order. */
  static Map<String, Object> valuesOf(Record row) {
    Map<String, Object> values = new LinkedHashMap<>();
    Map<String, Method> accessors = accessors(row.getClass());
    for (ColumnDef col : RowSchema.of(row.getClass()).columns()) {
      try {
        values.put(col.sqlName(), accessors.get(col.name()).invoke(row));
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("cannot read " + col.name() + " of " + row.getClass(), e);
      }
    }
    return values;
  }

  private static Map<String, Method> accessors(Class<?> type) {
    return ACCESSORS.computeIfAbsent(
        type,
        t -> {
          Map<String, Method> m = new LinkedHashMap<>();
          for (RecordComponent rc : t.getRecordComponents()) {
            Method accessor = rc.getAccessor();
            accessor.setAccessible(true);
            m.put(rc.getName(), accessor);
          }
          return m;
        });
  }

  /** Binds one value; enums go as their name, JSON as text, lists as SQL arrays. */
  static void bind(PreparedStatement ps, int index, Object value, Connection c)
      throws SQLException {
    switch (value) {
      case null -> ps.setNull(index, Types.NULL);
      case String s -> ps.setString(index, s);
      case Boolean b -> ps.setBoolean(index, b);
      case Integer i -> ps.setInt(index, i);
      case Long l -> ps.setLong(index, l);
      case Double d -> ps.setDouble(index, d);
      case Instant t -> ps.setObject(index, OffsetDateTime.ofInstant(t, ZoneOffset.UTC));
      case Enum<?> e -> ps.setString(index, e.name());
      // H2 stores a string bound to a JSON column as a JSON string literal; the UTF-8 bytes of the
      // JSON text are stored as the JSON value itself.
      case JsonNode j -> ps.setBytes(index, j.toString().getBytes(StandardCharsets.UTF_8));
      case List<?> l -> ps.setArray(index, c.createArrayOf("VARCHAR", l.toArray()));
      default ->
          throw new IllegalArgumentException(
              "unsupported column value " + value.getClass().getName());
    }
  }
}
