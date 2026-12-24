package ccsa.store;

import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The {@code pattern} rows as the pattern editor sees them (E17): reads and writes, the preview of
 * an unsaved pattern, the tool names seen and the most frequent unclassified commands. Matching
 * stored calls against a changed pattern is {@link PatternStore#rematch}.
 */
public final class PatternCatalog {

  /** Number of most recent tool calls a preview runs against. */
  public static final int PREVIEW_WINDOW = 10_000;

  /** Largest number of sample calls a preview returns. */
  public static final int PREVIEW_SAMPLES = 50;

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final String SELECT =
      "SELECT p.id, p.name, g.name, p.tool_glob, p.syntax, p.expression, p.field,"
          + " p.result_filter, p.priority, p.enabled, p.version, p.builtin"
          + " FROM pattern p LEFT JOIN pattern_group g ON g.id = p.group_id";

  private PatternCatalog() {}

  /** One stored pattern. */
  public record Stored(long id, PatternDef def, boolean builtin) {}

  /** One tool name with its number of stored calls. */
  public record ToolCount(String tool, long calls) {}

  /** A normalised unclassified command, its number of calls and one full example. */
  public record Unclassified(String tool, String command, long calls, String example) {}

  /** One tool call matched by a previewed pattern. */
  public record Sample(
      long toolCallId,
      String sessionId,
      String entryUuid,
      String toolUseId,
      String agentId,
      String tool,
      OffsetDateTime ts,
      String status,
      String input) {}

  /**
   * The outcome of a preview.
   *
   * @param scanned calls looked at: the most recent {@link #PREVIEW_WINDOW}
   * @param toolCalls of those, the calls of a tool the pattern applies to
   * @param matches of those, the calls the pattern matches
   * @param share {@code matches / toolCalls}, 0 when there are none
   * @param samples the most recent matches, at most {@link #PREVIEW_SAMPLES}
   */
  public record Preview(
      int scanned, int toolCalls, int matches, double share, List<Sample> samples) {}

  private static final String MATCH_MODE = "patterns.match-mode";

  /** The match mode set through the API; empty when it was never changed. */
  public static Optional<MatchMode> matchMode(Database db) {
    try (Connection c = db.dataSource().getConnection()) {
      return matchMode(c);
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the match mode", e);
    }
  }

  static Optional<MatchMode> matchMode(Connection c) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("SELECT setting FROM app_setting WHERE name = ?")) {
      ps.setString(1, MATCH_MODE);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? Optional.of(MatchMode.valueOf(rs.getString(1))) : Optional.empty();
      }
    }
  }

  /** Stores the match mode, which then overrides the one of the pattern file. */
  public static void setMatchMode(Database db, MatchMode mode) {
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement(
                      "MERGE INTO app_setting (name, setting) KEY (name) VALUES (?, ?)")) {
            ps.setString(1, MATCH_MODE);
            ps.setString(2, mode.name());
            return ps.executeUpdate();
          }
        });
  }

  /** All patterns, by group then name. */
  public static List<Stored> list(Database db) {
    List<Stored> out = query(db, SELECT, null);
    out.sort(
        Comparator.comparing(
                (Stored s) -> s.def().group(), Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(s -> s.def().name()));
    return out;
  }

  /** The enabled patterns, read on the caller's connection, so inside its transaction. */
  static List<Stored> listEnabled(Connection c) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE p.enabled ORDER BY p.name");
        ResultSet rs = ps.executeQuery()) {
      return read(rs);
    }
  }

  public static Optional<Stored> find(Database db, long id) {
    return query(db, SELECT + " WHERE p.id = ?", id).stream().findFirst();
  }

  public static Optional<Stored> findByName(Database db, String name) {
    return query(db, SELECT + " WHERE p.name = ?", name).stream().findFirst();
  }

  /** Inserts a pattern and returns its id. The name must be free. */
  public static long insert(Database db, PatternDef def) {
    return db.inTransaction(c -> insert(c, def, false));
  }

  /** Overwrites the pattern with the given id; an edited pattern is no longer built-in. */
  public static void update(Database db, long id, PatternDef def) {
    db.inTransaction(c -> update(c, id, def, false));
  }

  /**
   * Writes several changes in one transaction, so that an import is all or nothing. A pattern of
   * {@code inserts} or {@code updates} equal to a built-in one, whatever its version, is built-in.
   * The patterns of {@code deletions} are disabled and marked; {@link #delete} removes them once
   * their calls are re-matched.
   */
  public static void apply(
      Database db, List<PatternDef> inserts, Map<Long, PatternDef> updates, List<Long> deletions) {
    Map<String, PatternDef> builtin = new HashMap<>();
    PatternLibrary.builtinFile().patterns().forEach(d -> builtin.put(d.name(), d));
    db.inTransaction(
        c -> {
          for (PatternDef d : inserts) {
            insert(c, d, isBuiltin(d, builtin));
          }
          for (Map.Entry<Long, PatternDef> u : updates.entrySet()) {
            update(c, u.getKey(), u.getValue(), isBuiltin(u.getValue(), builtin));
          }
          try (PreparedStatement ps =
              c.prepareStatement(
                  "UPDATE pattern SET enabled = FALSE, deleting = TRUE WHERE id = ?")) {
            for (long id : deletions) {
              ps.setLong(1, id);
              ps.executeUpdate();
            }
          }
          return null;
        });
  }

  private static boolean isBuiltin(PatternDef d, Map<String, PatternDef> builtin) {
    PatternDef b = builtin.get(d.name());
    return b != null && withoutVersion(d).equals(withoutVersion(b));
  }

  private static PatternDef withoutVersion(PatternDef d) {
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
        1);
  }

  /** The patterns marked for deletion that are still there. */
  public static List<Stored> pendingDeletions(Database db) {
    return query(db, SELECT + " WHERE p.deleting ORDER BY p.name", null);
  }

  private static long insert(Connection c, PatternDef def, boolean builtin) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "INSERT INTO pattern (name, group_id, tool_glob, syntax, expression, field,"
                + " result_filter, priority, enabled, version, builtin) VALUES"
                + " (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            new String[] {"ID"})) {
      bind(c, ps, def);
      ps.setBoolean(11, builtin);
      ps.executeUpdate();
      try (ResultSet keys = ps.getGeneratedKeys()) {
        keys.next();
        return keys.getLong(1);
      }
    }
  }

  private static int update(Connection c, long id, PatternDef def, boolean builtin)
      throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "UPDATE pattern SET name = ?, group_id = ?, tool_glob = ?, syntax = ?,"
                + " expression = ?, field = ?, result_filter = ?, priority = ?,"
                + " enabled = ?, version = ?, builtin = ? WHERE id = ?")) {
      bind(c, ps, def);
      ps.setBoolean(11, builtin);
      ps.setLong(12, id);
      return ps.executeUpdate();
    }
  }

  /** Removes a pattern with its matches and statistics. */
  public static void delete(Database db, long id) {
    db.inTransaction(
        c -> {
          for (String sql :
              List.of(
                  "DELETE FROM tool_call_match WHERE pattern_id = ?",
                  "DELETE FROM pattern_stat_day WHERE pattern_id = ?",
                  "DELETE FROM pattern WHERE id = ?")) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
              ps.setLong(1, id);
              ps.executeUpdate();
            }
          }
          return null;
        });
  }

  /** The tool names seen, most called first. */
  public static List<ToolCount> tools(Database db) {
    List<ToolCount> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT tool, COUNT(*) FROM tool_call GROUP BY tool ORDER BY 2 DESC, 1");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        out.add(new ToolCount(rs.getString(1), rs.getLong(2)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read tool names", e);
    }
    return out;
  }

  /**
   * The most frequent shell commands no pattern matches, normalised to their first two words.
   *
   * @param limit the largest number of rows
   */
  public static List<Unclassified> unclassified(Database db, int limit) {
    Map<String, Long> counts = new HashMap<>();
    Map<String, String> examples = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT t.input FROM tool_call t WHERE t.tool = 'Bash' AND NOT EXISTS"
                    + " (SELECT 1 FROM tool_call_match m WHERE m.tool_call_id = t.id)"
                    + " ORDER BY t.id")) {
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          JsonNode input = parse(rs.getString(1));
          String command = input == null ? "" : input.path("command").asText("").strip();
          if (command.isEmpty()) {
            continue;
          }
          String key = normalise(command);
          counts.merge(key, 1L, Long::sum);
          examples.putIfAbsent(key, command);
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read unclassified commands", e);
    }
    return counts.entrySet().stream()
        .map(e -> new Unclassified("Bash", e.getKey(), e.getValue(), examples.get(e.getKey())))
        .sorted(
            Comparator.comparingLong(Unclassified::calls)
                .reversed()
                .thenComparing(Unclassified::command))
        .limit(limit)
        .toList();
  }

  /** The first two words of a command. */
  static String normalise(String command) {
    String[] words = command.strip().split("\\s+", 3);
    return words.length < 2 ? words[0] : words[0] + " " + words[1];
  }

  /**
   * Runs one compiled pattern over the most recent tool calls by timestamp.
   *
   * @param set a set holding only the previewed pattern, enabled
   */
  public static Preview preview(Database db, PatternSet set) {
    int scanned = 0;
    int toolCalls = 0;
    int matches = 0;
    List<Sample> samples = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT id, session_id, entry_uuid, tool_use_id, agent_id, tool, ts, status, input"
                    + " FROM tool_call ORDER BY ts DESC NULLS LAST, id DESC LIMIT ?")) {
      ps.setInt(1, PREVIEW_WINDOW);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          scanned++;
          String tool = rs.getString(6);
          if (!set.appliesTo(tool)) {
            continue;
          }
          toolCalls++;
          String text = rs.getString(9);
          String status = rs.getString(8);
          ToolCall call =
              new ToolCall(
                  rs.getString(4),
                  tool,
                  parse(text),
                  null,
                  status(status),
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  null);
          if (set.match(call).stream()
              .allMatch(p -> PatternId.UNCLASSIFIED_NAME.equals(p.name()))) {
            continue;
          }
          matches++;
          if (samples.size() < PREVIEW_SAMPLES) {
            samples.add(
                new Sample(
                    rs.getLong(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    tool,
                    rs.getObject(7, OffsetDateTime.class),
                    status,
                    text));
          }
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot preview the pattern", e);
    }
    double share = toolCalls == 0 ? 0 : (double) matches / toolCalls;
    return new Preview(scanned, toolCalls, matches, share, samples);
  }

  private static ToolCall.Status status(String text) {
    if (text == null) {
      return null;
    }
    for (ToolCall.Status s : ToolCall.Status.values()) {
      if (s.name().equals(text.toUpperCase(Locale.ROOT))) {
        return s;
      }
    }
    return null;
  }

  private static JsonNode parse(String text) {
    if (text == null) {
      return null;
    }
    try {
      return JSON.readTree(text);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("stored tool input is not JSON", e);
    }
  }

  private static List<Stored> query(Database db, String sql, Object arg) {
    List<Stored> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      if (arg != null) {
        ps.setObject(1, arg);
      }
      try (ResultSet rs = ps.executeQuery()) {
        out.addAll(read(rs));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read patterns", e);
    }
    return out;
  }

  private static List<Stored> read(ResultSet rs) throws SQLException {
    List<Stored> out = new ArrayList<>();
    while (rs.next()) {
      String tool = rs.getString(4);
      String filter = rs.getString(8);
      PatternDef def =
          new PatternDef(
              rs.getString(2),
              rs.getString(3),
              tool == null ? "*" : tool,
              Syntax.valueOf(rs.getString(5)),
              rs.getString(6),
              rs.getString(7),
              filter == null ? ResultFilter.ANY : ResultFilter.valueOf(filter),
              rs.getInt(9),
              rs.getBoolean(10),
              rs.getInt(11));
      out.add(new Stored(rs.getLong(1), def, rs.getBoolean(12)));
    }
    return out;
  }

  private static void bind(Connection c, PreparedStatement ps, PatternDef d) throws SQLException {
    ps.setString(1, d.name());
    ps.setObject(2, d.group() == null ? null : groupId(c, d.group()));
    ps.setString(3, d.tool());
    ps.setString(4, d.syntax().name());
    ps.setString(5, d.expression());
    ps.setString(6, d.field());
    ps.setString(7, d.resultFilter().name());
    ps.setInt(8, d.priority());
    ps.setBoolean(9, d.enabled());
    ps.setInt(10, d.version());
  }

  private static long groupId(Connection c, String name) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("MERGE INTO pattern_group (name) KEY (name) VALUES (?)")) {
      ps.setString(1, name);
      ps.executeUpdate();
    }
    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM pattern_group WHERE name = ?")) {
      ps.setString(1, name);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }
}
