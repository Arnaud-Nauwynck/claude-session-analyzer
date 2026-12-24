package ccsa.store;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.FileEventExtractor;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.FileRule;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.Entry;
import ccsa.core.model.EntryParser;
import ccsa.core.model.SourcePos;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.UserEntry;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;

/**
 * Re-runs file detection after file-access rules changed (E18), without re-parsing the sessions,
 * and refreshes {@code dir_stat}.
 *
 * <p>Only successful calls that a changed rule matches are redone: all their {@code file_event}
 * rows are replaced by those of the built-in rules plus the current rules, so the result is that of
 * a full re-index.
 *
 * <p>Cost: the result body is not stored, so each affected call reads its result line back with
 * {@link BodyReader}. The calls of a session are read in file and offset order, so a live file is
 * one seek per call and an archive copy is decompressed once. A call whose body can no longer be
 * read keeps its old events and is counted as unreadable.
 */
public final class FileRuleRematch {

  private static final ObjectMapper JSON = new ObjectMapper();

  private FileRuleRematch() {}

  /**
   * The outcome: calls scanned, calls whose files were detected again, and affected calls left
   * unchanged because their result could not be read.
   */
  public record Stats(long callsScanned, long callsRedetected, long callsUnreadable) {}

  /** A stored successful call that a changed rule matches. */
  record Affected(ToolCall call, String resultFile, long offset, int length) {}

  /** One row of {@code session_file}. */
  record Source(Path path, String headHash, Path archived) {}

  /**
   * Re-detects the files of the calls matched by any of the changed rules.
   *
   * @param db the database
   * @param ctx the extract context holding the whole rule list AFTER the change
   * @param changed the rules that changed: for an edit, both the old and the new version; for a
   *     creation the new one; for a deletion the old one
   * @param progress receives the number of calls scanned so far, after each session
   */
  public static Stats rematch(
      Database db, ExtractContext ctx, Collection<FileRule> changed, LongConsumer progress) {
    long scanned = 0;
    long redetected = 0;
    long unreadable = 0;
    for (String sessionId : sessionIds(db)) {
      // One transaction per session, on the writer thread, so no ingest can slip in between.
      Stats s = db.write(() -> rematchSession(db, sessionId, ctx, changed));
      scanned += s.callsScanned();
      redetected += s.callsRedetected();
      unreadable += s.callsUnreadable();
      progress.accept(scanned);
    }
    return new Stats(scanned, redetected, unreadable);
  }

  private static List<String> sessionIds(Database db) {
    List<String> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT session_id FROM session ORDER BY session_id");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        out.add(rs.getString(1));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read sessions", e);
    }
    return out;
  }

  private static Stats rematchSession(
      Database db, String sessionId, ExtractContext ctx, Collection<FileRule> changed)
      throws SQLException {
    try (Connection c = db.dataSource().getConnection()) {
      return Database.transaction(c, tx -> redetect(tx, sessionId, ctx, changed));
    }
  }

  private static Stats redetect(
      Connection c, String sessionId, ExtractContext ctx, Collection<FileRule> changed)
      throws SQLException {
    String cwd = null;
    long projectId = 0;
    try (PreparedStatement ps =
        c.prepareStatement("SELECT cwd, project_id FROM session WHERE session_id = ?")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        if (rs.next()) {
          cwd = rs.getString(1);
          projectId = rs.getLong(2);
        }
      }
    }
    List<Affected> affected = new ArrayList<>();
    long scanned = 0;
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT tool_use_id, tool, input, status, agent_id, entry_uuid, ts, result_file,"
                + " result_byte_offset, result_byte_length, cwd FROM tool_call"
                + " WHERE session_id = ?"
                + " ORDER BY id")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          scanned++;
          if (cwd == null || !ToolCall.Status.OK.name().equals(rs.getString(4))) {
            continue;
          }
          ToolCall call =
              call(
                  rs.getString(1),
                  rs.getString(2),
                  parseJson(rs.getString(3)),
                  null,
                  rs.getString(5),
                  rs.getString(6),
                  instant(rs.getObject(7, OffsetDateTime.class)),
                  rs.getString(11));
          if (changed.stream().anyMatch(r -> r.matches(call))) {
            affected.add(new Affected(call, rs.getString(8), rs.getLong(9), rs.getInt(10)));
          }
        }
      }
    }
    if (affected.isEmpty()) {
      return new Stats(scanned, 0, 0);
    }

    Set<Long> ancestors = new LinkedHashSet<>(PathStore.ancestorsOfSession(c, sessionId));
    Map<String, Source> sources = sourcesOf(c, sessionId);
    PathStore paths = new PathStore(c, projectId);
    Set<Long> touched = new LinkedHashSet<>();
    List<Map<String, Object>> rows = new ArrayList<>();
    long redetected = 0;
    long unreadable = 0;
    // Hook events come from the capture log, not from the call: they stay, and still replace the
    // heuristic events they replaced at ingest.
    Set<List<String>> hooked = hookEventsOf(c, sessionId);
    try (BodyReader.Sequential bodies = new BodyReader.Sequential();
        PreparedStatement del =
            c.prepareStatement(
                "DELETE FROM file_event WHERE session_id = ? AND tool_use_id = ?"
                    + " AND source <> 'HOOK'")) {
      // By position in the files, not by call: see BodyReader.Sequential.
      affected.sort(
          Comparator.comparing(Affected::resultFile, Comparator.nullsFirst(String::compareTo))
              .thenComparingLong(Affected::offset));
      for (Affected a : affected) {
        ToolResultBlock result = readResult(a, sources.get(a.resultFile()), bodies);
        if (result == null) {
          unreadable++;
          continue;
        }
        ToolCall old = a.call();
        ToolCall call =
            call(
                old.toolUseId(),
                old.name(),
                old.input(),
                result,
                old.agentId(),
                old.entryUuid(),
                old.timestamp(),
                old.cwd());
        redetected++;
        del.setString(1, sessionId);
        del.setString(2, call.toolUseId());
        del.addBatch();
        for (FileEventRow event : FileEventExtractor.eventsOfCall(sessionId, cwd, call, ctx)) {
          if (event.source() == FileEventRow.Source.BASH_HEURISTIC
              && hooked.contains(List.of(call.toolUseId(), event.kind().name(), event.absPath()))) {
            continue;
          }
          Map<String, Object> row = IngestWriter.valuesOf(event);
          long pathId =
              paths.pathId(PathStore.relPathOf(event.repoRelPath(), event.absPath()), false);
          row.put("path_id", pathId);
          touched.add(pathId);
          rows.add(row);
        }
      }
      del.executeBatch();
    } catch (IOException e) {
      // Only closing an archive can throw here.
      throw new UncheckedIOException(e);
    }
    IngestWriter.insertRows(c, "file_event", rows);
    ancestors.addAll(PathStore.ancestorsOf(c, touched));
    PathStore.refreshDirStats(c, ancestors);
    return new Stats(scanned, redetected, unreadable);
  }

  /** Tool use id, kind and absolute path of the hook events of one session. */
  private static Set<List<String>> hookEventsOf(Connection c, String sessionId)
      throws SQLException {
    Set<List<String>> out = new HashSet<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT tool_use_id, kind, abs_path FROM file_event"
                + " WHERE session_id = ? AND source = 'HOOK' AND tool_use_id IS NOT NULL")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(List.of(rs.getString(1), rs.getString(2), rs.getString(3)));
        }
      }
    }
    return out;
  }

  /**
   * As {@link #call(String, String, JsonNode, ToolResultBlock, String, String, Instant, String)}.
   */
  static ToolCall call(
      String toolUseId,
      String tool,
      JsonNode input,
      ToolResultBlock result,
      String agentId,
      String entryUuid,
      Instant ts) {
    return call(toolUseId, tool, input, result, agentId, entryUuid, ts, null);
  }

  /** A successful call, with what file detection reads of it. */
  static ToolCall call(
      String toolUseId,
      String tool,
      JsonNode input,
      ToolResultBlock result,
      String agentId,
      String entryUuid,
      Instant ts,
      String cwd) {
    return new ToolCall(
        toolUseId,
        tool,
        input,
        result,
        ToolCall.Status.OK,
        null,
        agentId,
        entryUuid,
        null,
        null,
        ts,
        null,
        null,
        null,
        null,
        cwd);
  }

  /** The source files of a session by file name, as {@code tool_call.result_file} records them. */
  static Map<String, Source> sourcesOf(Connection c, String sessionId) throws SQLException {
    Map<String, Source> out = new LinkedHashMap<>();
    try (PreparedStatement ps =
        c.prepareStatement(
            "SELECT path, head_hash, archived_path FROM session_file WHERE session_id = ?"
                + " ORDER BY path")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          Path path = Path.of(rs.getString(1));
          String archived = rs.getString(3);
          out.put(
              path.getFileName().toString(),
              new Source(path, rs.getString(2), archived == null ? null : Path.of(archived)));
        }
      }
    }
    return out;
  }

  /** The tool_result block of a call, read back from its source line, or null when unreadable. */
  static ToolResultBlock readResult(Affected a, Source source) {
    return readResult(a, source, null);
  }

  /** As {@link #readResult(Affected, Source)}, through a reader of many positions when given. */
  private static ToolResultBlock readResult(
      Affected a, Source source, BodyReader.Sequential bodies) {
    if (source == null || a.offset() < 0 || a.length() < 0) {
      return null;
    }
    try {
      byte[] line =
          bodies == null
              ? BodyReader.read(
                  source.path(), source.headHash(), source.archived(), a.offset(), a.length())
              : bodies.read(
                  source.path(), source.headHash(), source.archived(), a.offset(), a.length());
      if (!(JSON.readTree(line) instanceof ObjectNode raw)) {
        return null;
      }
      Entry entry = EntryParser.parse(raw, new SourcePos(source.path(), 0, a.offset(), a.length()));
      if (entry instanceof UserEntry user && user.message() != null) {
        for (ContentBlock block : user.message().content()) {
          if (block instanceof ToolResultBlock result
              && a.call().toolUseId().equals(result.toolUseId())) {
            return result;
          }
        }
      }
      return null;
    } catch (IOException e) {
      return null;
    }
  }

  static Instant instant(OffsetDateTime t) {
    return t == null ? null : t.toInstant();
  }

  static JsonNode parseJson(String text) {
    if (text == null) {
      return null;
    }
    try {
      return JSON.readTree(text);
    } catch (IOException e) {
      throw new IllegalStateException("stored tool input is not JSON", e);
    }
  }
}
