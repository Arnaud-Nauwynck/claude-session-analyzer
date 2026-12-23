package ccsa.store;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.FileEventExtractor;
import ccsa.core.extract.FileEventRow;
import ccsa.core.extract.FileRule;
import ccsa.core.extract.FileRules;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.session.ToolCall;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The {@code file_rule} rows: user-defined file-access rules (E18) edited through the API. Enabled
 * rules apply to every index run (see {@link #withStoredRules}); applying a change to the calls
 * already stored is {@link FileRuleRematch#rematch}.
 */
public final class FileRuleStore {

  /** Number of most recent tool calls a preview runs against. */
  public static final int PREVIEW_WINDOW = 10_000;

  /** Largest number of sample calls a preview returns. */
  public static final int PREVIEW_SAMPLES = 50;

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final String COLUMNS =
      "pattern, syntax, kind, from_source, json_path, parser, regex, filters, enabled";

  private FileRuleStore() {}

  /**
   * A rule as it is written in a pattern file; see {@link FileRules} for the values and which of
   * them go together.
   *
   * @param syntax the pattern syntax, or null for {@code RULE}
   * @param field the JSONPath of an {@code input} rule, else null
   * @param parser the parser of an {@code output} rule, or null for the default
   * @param filter path globs, never null
   */
  public record RuleDef(
      String pattern,
      String syntax,
      String kind,
      String from,
      String field,
      String parser,
      String regex,
      List<String> filter,
      boolean enabled) {

    public RuleDef {
      filter = filter == null ? List.of() : List.copyOf(filter);
    }

    /**
     * The compiled rule, whether or not it is enabled.
     *
     * @throws PatternFileException with every problem of the rule
     */
    public FileRule compile() {
      ObjectNode node = JSON.createObjectNode();
      put(node, "pattern", pattern);
      put(node, "syntax", syntax);
      put(node, "kind", kind);
      put(node, "from", from);
      put(node, "field", field);
      put(node, "parser", parser);
      put(node, "regex", regex);
      if (!filter.isEmpty()) {
        filter.forEach(node.putArray("filter")::add);
      }
      return FileRules.parse(List.of(node)).get(0);
    }

    private static void put(ObjectNode node, String key, String value) {
      if (value != null) {
        node.put(key, value);
      }
    }
  }

  /** One stored rule. */
  public record Stored(long id, RuleDef def) {}

  /** A file event that a previewed rule adds to a call. */
  public record AddedFile(String path, String kind) {}

  /**
   * One call matched by a previewed rule.
   *
   * @param files the events the rule adds to those of the built-in rules
   * @param resultReadable false when the rule reads the output and the result can no longer be read
   */
  public record Sample(
      String sessionId,
      String entryUuid,
      String toolUseId,
      String agentId,
      String tool,
      OffsetDateTime ts,
      String input,
      List<AddedFile> files,
      boolean resultReadable) {}

  /**
   * The outcome of a preview.
   *
   * @param scanned calls looked at: the most recent {@link #PREVIEW_WINDOW}
   * @param matches of those, the successful calls the rule matches
   * @param samples the most recent matches, at most {@link #PREVIEW_SAMPLES}
   */
  public record Preview(int scanned, int matches, List<Sample> samples) {}

  /** All rules, in creation order. */
  public static List<Stored> list(Database db) {
    return query(db, "", null);
  }

  /** The rule with the given id, if it exists. */
  public static Optional<Stored> find(Database db, long id) {
    return query(db, " WHERE id = ?", id).stream().findFirst();
  }

  /** Inserts a rule, which must compile, and returns its id. */
  public static long insert(Database db, RuleDef def) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement(
                      "INSERT INTO file_rule (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                      new String[] {"ID"})) {
            bind(ps, def);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
              keys.next();
              return keys.getLong(1);
            }
          }
        });
  }

  /** Replaces a rule, which must compile. */
  public static void update(Database db, long id, RuleDef def) {
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement(
                      "UPDATE file_rule SET pattern = ?, syntax = ?, kind = ?, from_source = ?,"
                          + " json_path = ?, parser = ?, regex = ?, filters = ?, enabled = ?"
                          + " WHERE id = ?")) {
            bind(ps, def);
            ps.setLong(10, id);
            return ps.executeUpdate();
          }
        });
  }

  /** Deletes a rule. */
  public static void delete(Database db, long id) {
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps = c.prepareStatement("DELETE FROM file_rule WHERE id = ?")) {
            ps.setLong(1, id);
            return ps.executeUpdate();
          }
        });
  }

  /** The context with the enabled stored rules added after its own file rules. */
  public static ExtractContext withStoredRules(Database db, ExtractContext ctx) {
    List<FileRule> rules = new ArrayList<>(ctx.fileRules());
    for (Stored s : list(db)) {
      if (s.def().enabled()) {
        rules.add(s.def().compile());
      }
    }
    return ctx.withFileRules(rules);
  }

  /**
   * Runs one unsaved rule over the most recent calls. Nothing is written.
   *
   * @param ctx the context for path normalization; its file rules are ignored
   */
  public static Preview preview(Database db, ExtractContext ctx, FileRule rule) {
    ExtractContext without = ctx.withFileRules(List.of());
    ExtractContext with = ctx.withFileRules(List.of(rule));
    int scanned = 0;
    int matches = 0;
    List<Sample> samples = new ArrayList<>();
    Map<String, Map<String, FileRuleRematch.Source>> sources = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT t.tool_use_id, t.tool, t.input, t.status, t.agent_id, t.entry_uuid, t.ts,"
                    + " t.result_file, t.result_byte_offset, t.result_byte_length, t.session_id,"
                    + " s.cwd, t.cwd FROM tool_call t JOIN session s ON s.session_id = t.session_id"
                    + " ORDER BY t.ts DESC NULLS LAST, t.id DESC LIMIT ?")) {
      ps.setInt(1, PREVIEW_WINDOW);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          scanned++;
          if (!ToolCall.Status.OK.name().equals(rs.getString(4))) {
            continue;
          }
          OffsetDateTime ts = rs.getObject(7, OffsetDateTime.class);
          String input = rs.getString(3);
          ToolCall call =
              FileRuleRematch.call(
                  rs.getString(1),
                  rs.getString(2),
                  FileRuleRematch.parseJson(input),
                  null,
                  rs.getString(5),
                  rs.getString(6),
                  FileRuleRematch.instant(ts));
          if (!rule.matches(call)) {
            continue;
          }
          matches++;
          if (samples.size() >= PREVIEW_SAMPLES) {
            continue;
          }
          String sessionId = rs.getString(11);
          Map<String, FileRuleRematch.Source> files = sources.get(sessionId);
          if (files == null) {
            files = FileRuleRematch.sourcesOf(c, sessionId);
            sources.put(sessionId, files);
          }
          ToolResultBlock result =
              FileRuleRematch.readResult(
                  new FileRuleRematch.Affected(call, rs.getString(8), rs.getLong(9), rs.getInt(10)),
                  files.get(rs.getString(8)));
          ToolCall full =
              FileRuleRematch.call(
                  call.toolUseId(),
                  call.name(),
                  call.input(),
                  result,
                  call.agentId(),
                  call.entryUuid(),
                  call.timestamp(),
                  rs.getString(13));
          samples.add(
              new Sample(
                  sessionId,
                  call.entryUuid(),
                  call.toolUseId(),
                  call.agentId(),
                  call.name(),
                  ts,
                  input,
                  added(sessionId, rs.getString(12), full, without, with),
                  result != null || rule.from() != FileRule.From.OUTPUT));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot preview a file rule", e);
    }
    return new Preview(scanned, matches, samples);
  }

  private static List<AddedFile> added(
      String sessionId, String cwd, ToolCall call, ExtractContext without, ExtractContext with) {
    Set<AddedFile> builtin =
        new HashSet<>(filesOf(FileEventExtractor.eventsOfCall(sessionId, cwd, call, without)));
    return filesOf(FileEventExtractor.eventsOfCall(sessionId, cwd, call, with)).stream()
        .filter(f -> !builtin.contains(f))
        .toList();
  }

  private static List<AddedFile> filesOf(List<FileEventRow> events) {
    return events.stream()
        .map(e -> new AddedFile(PathStore.relPathOf(e.repoRelPath(), e.absPath()), e.kind().name()))
        .toList();
  }

  private static List<Stored> query(Database db, String where, Long id) {
    List<Stored> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT " + COLUMNS + ", id FROM file_rule" + where + " ORDER BY id")) {
      if (id != null) {
        ps.setLong(1, id);
      }
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(
              new Stored(
                  rs.getLong(10),
                  new RuleDef(
                      rs.getString(1),
                      rs.getString(2),
                      rs.getString(3),
                      rs.getString(4),
                      rs.getString(5),
                      rs.getString(6),
                      rs.getString(7),
                      readFilters(rs.getString(8)),
                      rs.getBoolean(9))));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read file rules", e);
    }
    return out;
  }

  private static void bind(PreparedStatement ps, RuleDef def) throws SQLException {
    ps.setString(1, def.pattern());
    ps.setString(2, def.syntax() == null ? "RULE" : def.syntax());
    ps.setString(3, def.kind());
    ps.setString(4, def.from());
    ps.setString(5, def.field());
    ps.setString(6, def.parser());
    ps.setString(7, def.regex());
    ps.setString(8, writeFilters(def.filter()));
    ps.setBoolean(9, def.enabled());
  }

  private static String writeFilters(List<String> filters) {
    try {
      return filters.isEmpty() ? null : JSON.writeValueAsString(filters);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot write path filters", e);
    }
  }

  private static List<String> readFilters(String text) {
    if (text == null) {
      return List.of();
    }
    try {
      return JSON.readValue(text, new TypeReference<List<String>>() {});
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("stored path filters are not a JSON list", e);
    }
  }
}
