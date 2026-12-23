package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The read API over an indexed corpus of two sessions: session grid, header, timeline paging,
 * session extracts, cross-session extract grids, schema, values, projects, raw entries and digest.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RestEndpointsTest {

  static final String S1 = "sess-rest-1";
  static final String S2 = "sess-rest-2";
  static final String ENTRY_UUID = "uuid-rest-entry-1";
  static final Path HOME = tempDir("ccsa-rest-home");
  static final Path FILES = tempDir("ccsa-rest-files");

  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void seed() throws Exception {
    Path jsonl = FILES.resolve(S2 + ".jsonl");
    String line =
        "{\"type\":\"user\",\"uuid\":\""
            + ENTRY_UUID
            + "\",\"sessionId\":\""
            + S2
            + "\",\"timestamp\":\"2026-12-20T11:00:00Z\",\"message\":{\"role\":\"user\",\"content\":\"hello\"},"
            + "\"note\":\"sk-ant-api03-FAKEFAKEFAKEFAKEFAKE0123456789\"}\n";
    String reply =
        "{\"type\":\"assistant\",\"uuid\":\"uuid-rest-reply\",\"parentUuid\":\""
            + ENTRY_UUID
            + "\",\"sessionId\":\""
            + S2
            + "\",\"timestamp\":\"2026-12-20T11:00:01Z\",\"message\":{\"id\":\"m1\","
            + "\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"Hi there\"}]}}\n";
    Files.writeString(jsonl, line + reply, StandardCharsets.UTF_8);

    try (Connection c = db.dataSource().getConnection()) {
      exec(
          c,
          "MERGE INTO project (encoded_dir, cwd, display_name) KEY (encoded_dir) VALUES (?, ?, ?)",
          "-rest-proj",
          "/rest/proj",
          "rest proj");
      exec(
          c,
          "MERGE INTO session (session_id, project, start, \"end\", turns, input_tokens, output_tokens,"
              + " cache_read_tokens, cache_creation_tokens) KEY (session_id)"
              + " VALUES (?, ?, ?, ?, 2, 10, 20, 30, 40)",
          S1,
          "-rest-proj",
          ts("2026-12-20T10:00:00Z"),
          ts("2026-12-20T10:10:00Z"));
      exec(
          c,
          "MERGE INTO session (session_id, project, start, \"end\", turns) KEY (session_id)"
              + " VALUES (?, ?, ?, ?, 1)",
          S2,
          "-rest-proj",
          ts("2026-12-20T11:00:00Z"),
          ts("2026-12-20T11:05:00Z"));

      exec(
          c,
          "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)",
          S1,
          "uuid-p1",
          ts("2026-12-20T10:00:00Z"),
          "first prompt",
          12);
      exec(
          c,
          "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)",
          S1,
          "uuid-p2",
          ts("2026-12-20T10:05:00Z"),
          "second prompt",
          13);
      for (int i = 1; i <= 3; i++) {
        exec(
            c,
            "INSERT INTO tool_call (session_id, tool_use_id, entry_uuid, tool, status, input, ts)"
                + " VALUES (?, ?, ?, ?, ?, CAST(? AS JSON), ?)",
            S1,
            "toolu_" + i,
            "uuid-t" + i,
            "Bash",
            "ok",
            "{\"command\":\"ls " + i + "\"}",
            ts("2026-12-20T10:01:0" + i + "Z"));
      }
      exec(
          c,
          "INSERT INTO tool_call (session_id, agent_id, tool_use_id, entry_uuid, tool, status, input, ts)"
              + " VALUES (?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?)",
          S1,
          "agent-1",
          "toolu_sub",
          "uuid-sub",
          "Read",
          "ok",
          "{\"file_path\":\"/x\"}",
          ts("2026-12-20T10:02:00Z"));
      exec(
          c,
          "INSERT INTO task_event (session_id, entry_uuid, tool_use_id, ts, source, task_key,"
              + " title, status, is_final) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
          S1,
          "uuid-task",
          "toolu_task",
          ts("2026-12-20T10:03:00Z"),
          "TASK_CREATE",
          "1",
          "write tests",
          "pending",
          true);
      exec(
          c,
          "INSERT INTO session_file (path, session_id, size) VALUES (?, ?, ?)",
          jsonl.toString(),
          S2,
          Files.size(jsonl));
      exec(
          c,
          "UPDATE session SET git_branch = 'main', models = ARRAY['opus', 'haiku']"
              + " WHERE session_id = ?",
          S1);
      exec(
          c,
          "UPDATE session SET git_branch = 'dev', models = ARRAY['opus'] WHERE session_id = ?",
          S2);
      // Two writes of one file, one delete of another and a read: two files changed.
      String[][] events = {
        {"/x/a", "WRITTEN"}, {"/x/a", "WRITTEN"}, {"/x/b", "DELETED"}, {"/x/c", "READ"}
      };
      for (String[] event : events) {
        exec(
            c,
            "INSERT INTO file_event (session_id, abs_path, kind, source, confidence)"
                + " VALUES (?, ?, ?, 'TOOL', 'EXACT')",
            S1,
            event[0],
            event[1]);
      }
      exec(c, "INSERT INTO error_event (session_id, kind) VALUES (?, 'TOOL_ERROR')", S1);
    }
  }

  @Test
  void sessionGridCountsChangedFilesAndErrorsAndSortsByThem() throws IOException {
    JsonNode rows =
        sessions("{\"sortModel\":[{\"colId\":\"filesChanged\",\"sort\":\"desc\"}]}").get("rows");
    assertThat(rows.get(0).get("sessionId").asText()).isEqualTo(S1);
    assertThat(rows.get(0).get("filesChanged").asLong()).isEqualTo(2);
    assertThat(rows.get(0).get("errors").asLong()).isEqualTo(1);
    assertThat(rows.get(1).get("filesChanged").asLong()).isZero();

    JsonNode filtered =
        sessions(
            "{\"filterModel\":{\"errors\":{\"filterType\":\"number\",\"type\":\"greaterThan\","
                + "\"filter\":0}}}");
    assertThat(filtered.get("lastRow").asLong()).isEqualTo(1);

    assertThat(rest.getForEntity("/api/v1/extracts/E01/schema", String.class).getBody())
        .contains("filesChanged")
        .contains("errors");
    assertThat(
            postJson("/api/v1/extracts/E01/export?format=csv", "{}")
                .getBody()
                .lines()
                .findFirst()
                .orElseThrow())
        .contains("files")
        .contains("errors");
  }

  @Test
  void sessionGridTakesMultiFiltersOnProjectBranchAndModel() throws IOException {
    assertThat(multi("models", "haiku").get("lastRow").asLong()).isEqualTo(1);
    assertThat(multi("models", "opus").get("lastRow").asLong()).isEqualTo(2);
    assertThat(multi("gitBranch", "dev").get("rows").get(0).get("sessionId").asText())
        .isEqualTo(S2);
    assertThat(multi("project", "-rest-proj").get("lastRow").asLong()).isEqualTo(2);

    String models = rest.getForEntity("/api/v1/extracts/E01/values/models", String.class).getBody();
    assertThat(JSON.readTree(models)).extracting(JsonNode::asText).containsExactly("opus", "haiku");
    String searched =
        rest.getForEntity("/api/v1/extracts/E01/values/models?q=HAI", String.class).getBody();
    assertThat(JSON.readTree(searched)).extracting(JsonNode::asText).containsExactly("haiku");
  }

  private JsonNode multi(String column, String value) throws IOException {
    return sessions(
        "{\"filterModel\":{\""
            + column
            + "\":{\"filterType\":\"multi\",\"values\":[\""
            + value
            + "\"]}}}");
  }

  private JsonNode sessions(String request) throws IOException {
    ResponseEntity<String> r = postJson("/api/v1/sessions/query", request);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  @Test
  void sessionGridListsIndexedSessions() {
    ResponseEntity<String> r =
        postJson("/api/v1/sessions/query", "{\"startRow\":0,\"endRow\":100}");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody()).contains(S1).contains(S2);
    assertThat(r.getHeaders().getFirst("X-Ccsa-Redaction")).isEqualTo("enabled");
  }

  @Test
  void sessionHeaderHasRowCounts() throws IOException {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/sessions/" + S1, String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode body = JSON.readTree(r.getBody());
    assertThat(body.get("sessionId").asText()).isEqualTo(S1);
    assertThat(body.get("rowCounts").get("E08").asLong()).isEqualTo(2);
    assertThat(body.get("rowCounts").get("E03").asLong()).isEqualTo(4);
    assertThat(body.get("session").get("turns").asInt()).isEqualTo(2);
  }

  @Test
  void unknownSessionIsNotFound() {
    assertThat(rest.getForEntity("/api/v1/sessions/no-such-session", String.class).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void timelineIsPagedByOpaqueCursor() throws IOException {
    // 2 prompts + 4 tool calls for S1
    JsonNode first =
        JSON.readTree(
            rest.getForEntity("/api/v1/sessions/" + S1 + "/timeline?limit=4", String.class)
                .getBody());
    assertThat(first.get("items")).hasSize(4);
    String cursor = first.get("nextCursor").asText();
    assertThat(cursor).isNotBlank();

    JsonNode second =
        JSON.readTree(
            rest.getForEntity(
                    "/api/v1/sessions/" + S1 + "/timeline?limit=4&cursor=" + cursor, String.class)
                .getBody());
    assertThat(second.get("items")).hasSize(2);
    assertThat(second.get("nextCursor").isNull()).isTrue();
  }

  @Test
  void conversationTimelineHasAssistantTextAndNoSubagentRows() throws IOException {
    JsonNode s1 =
        JSON.readTree(
            rest.getForEntity(
                    "/api/v1/sessions/" + S1 + "/timeline?conversation=true", String.class)
                .getBody());
    // 2 prompts + 3 main-agent tool calls; S1 has no file, hence no assistant text
    assertThat(s1.get("items")).hasSize(5);

    JsonNode s2 =
        JSON.readTree(
            rest.getForEntity(
                    "/api/v1/sessions/" + S2 + "/timeline?conversation=true", String.class)
                .getBody());
    assertThat(s2.get("items")).hasSize(1);
    assertThat(s2.get("items").get(0).get("kind").asText()).isEqualTo("assistant_text");
    assertThat(s2.get("items").get(0).get("text").asText()).isEqualTo("Hi there");
  }

  @Test
  void conversationTimelineOfOneSubagent() throws IOException {
    JsonNode agent =
        JSON.readTree(
            rest.getForEntity(
                    "/api/v1/sessions/" + S1 + "/timeline?conversation=true&agentId=agent-1",
                    String.class)
                .getBody());
    assertThat(agent.get("items")).hasSize(1);
    assertThat(agent.get("items").get(0).get("agentId").asText()).isEqualTo("agent-1");
  }

  @Test
  void timelineRejectsBadLimitAndCursor() {
    assertThat(
            rest.getForEntity("/api/v1/sessions/" + S1 + "/timeline?limit=0", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            rest.getForEntity("/api/v1/sessions/" + S1 + "/timeline?cursor=%%%", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void sessionExtractReturnsRowsAndCanDropSubagents() throws IOException {
    JsonNode all =
        JSON.readTree(
            rest.getForEntity("/api/v1/sessions/" + S1 + "/extracts/E03", String.class).getBody());
    assertThat(all.get("rows")).hasSize(4);
    assertThat(all.get("truncated").asBoolean()).isFalse();

    JsonNode mainOnly =
        JSON.readTree(
            rest.getForEntity(
                    "/api/v1/sessions/" + S1 + "/extracts/E03?includeSubagents=false", String.class)
                .getBody());
    assertThat(mainOnly.get("rows")).hasSize(3);
  }

  @Test
  void sessionExtractServesTaskTimeline() throws IOException {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/sessions/" + S1 + "/extracts/E09", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode rows = JSON.readTree(r.getBody()).get("rows");
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).get("taskKey").asText()).isEqualTo("1");
    assertThat(rows.get(0).get("title").asText()).isEqualTo("write tests");
    assertThat(rows.get(0).get("status").asText()).isEqualTo("pending");
    assertThat(rows.get(0).get("isFinal").asBoolean()).isTrue();
  }

  @Test
  void unknownExtractIsNotFound() {
    assertThat(
            rest.getForEntity("/api/v1/sessions/" + S1 + "/extracts/E04", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void crossSessionExtractQueryAndSchema() throws IOException {
    ResponseEntity<String> q =
        postJson("/api/v1/extracts/E03/query", "{\"startRow\":0,\"endRow\":100}");
    assertThat(q.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(JSON.readTree(q.getBody()).get("lastRow").asLong()).isEqualTo(4);

    ResponseEntity<String> noSub =
        postJsonParams(
            "/api/v1/extracts/E03/query?includeSubagents=false", "{\"startRow\":0,\"endRow\":100}");
    assertThat(JSON.readTree(noSub.getBody()).get("lastRow").asLong()).isEqualTo(3);

    ResponseEntity<String> schema = rest.getForEntity("/api/v1/extracts/E03/schema", String.class);
    assertThat(schema.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(schema.getBody()).contains("toolUseId");
  }

  @Test
  void distinctValuesOfAColumn() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/extracts/E03/values/tool", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody()).contains("Bash").contains("Read");
  }

  @Test
  void projectsSumSessionsAndTokens() throws IOException {
    JsonNode projects =
        JSON.readTree(rest.getForEntity("/api/v1/projects", String.class).getBody());
    JsonNode proj = null;
    for (JsonNode p : projects) {
      if ("-rest-proj".equals(p.get("encodedDir").asText())) {
        proj = p;
      }
    }
    assertThat(proj).isNotNull();
    assertThat(proj.get("sessionCount").asLong()).isEqualTo(2);
    assertThat(proj.get("inputTokens").asLong()).isEqualTo(10);
    assertThat(proj.get("cacheCreationTokens").asLong()).isEqualTo(40);
  }

  @Test
  void rawEntryIsReadFromTheSessionFile() {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/sessions/" + S2 + "/entries/" + ENTRY_UUID, String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody()).contains(ENTRY_UUID).contains("hello");

    assertThat(
            rest.getForEntity("/api/v1/sessions/" + S2 + "/entries/missing", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void rawEntryIsMaskedUnlessALocalRequestRevealsIt() {
    String url = "/api/v1/sessions/" + S2 + "/entries/" + ENTRY_UUID;

    ResponseEntity<String> masked = rest.getForEntity(url, String.class);
    assertThat(masked.getHeaders().getFirst("X-Ccsa-Reveal")).isEqualTo("available");
    assertThat(masked.getBody()).contains("<REDACTED:token>").doesNotContain("FAKEFAKE");

    ResponseEntity<String> revealed = rest.getForEntity(url + "?reveal=true", String.class);
    assertThat(revealed.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(revealed.getHeaders().getFirst("X-Ccsa-Redaction")).isEqualTo("revealed");
    assertThat(revealed.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(revealed.getBody()).contains("FAKEFAKE");

    HttpHeaders proxied = new HttpHeaders();
    proxied.set("X-Forwarded-For", "10.0.0.5");
    ResponseEntity<String> refused =
        rest.exchange(
            url + "?reveal=true", HttpMethod.GET, new HttpEntity<>(proxied), String.class);
    assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(refused.getBody()).doesNotContain("FAKEFAKE");
  }

  @Test
  void digestRendersInMarkdownAndJson() {
    ResponseEntity<String> md =
        rest.getForEntity("/api/v1/sessions/" + S2 + "/digest", String.class);
    assertThat(md.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(md.getBody()).isNotBlank();

    ResponseEntity<String> json =
        rest.getForEntity("/api/v1/sessions/" + S2 + "/digest?format=json", String.class);
    assertThat(json.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(json.getBody()).contains("{");

    assertThat(
            rest.getForEntity("/api/v1/sessions/" + S2 + "/digest?format=xml", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void openApiListsEveryOperation() {
    String doc = rest.getForEntity("/v3/api-docs", String.class).getBody();
    assertThat(doc)
        .contains(
            "listProjects",
            "querySessions",
            "getSession\"",
            "getSessionTimeline",
            "exportSessionTimeline",
            "getSessionExtract",
            "getSessionEntry",
            "getSessionDigest",
            "queryExtract",
            "getExtractSchema",
            "getExtractValues");
  }

  @Test
  void openApiDeclaresTheFileFilters() throws IOException {
    String doc = rest.getForEntity("/v3/api-docs", String.class).getBody();
    JsonNode paths = JSON.readTree(doc).get("paths");
    for (String path :
        new String[] {
          "/tree",
          "/query",
          "/{pathId}/summary",
          "/{pathId}/messages/query",
          "/{pathId}/series",
          "/{pathId}/sessions"
        }) {
      JsonNode operation = paths.get("/api/v1/files" + path).elements().next();
      assertThat(operation.get("parameters"))
          .extracting(p -> p.get("name").asText())
          .as(path)
          .contains("from", "to", "session", "branch", "pattern", "source", "includeSubagents")
          .doesNotContain("params");
    }
  }

  private ResponseEntity<String> postJson(String url, String json) {
    return postJsonParams(url, json);
  }

  private ResponseEntity<String> postJsonParams(String url, String json) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(json, headers), String.class);
  }

  private static void exec(Connection c, String sql, Object... args) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        Object a = args[i];
        if (a instanceof OffsetDateTime t) {
          ps.setObject(i + 1, t);
        } else {
          ps.setObject(i + 1, a);
        }
      }
      ps.executeUpdate();
    }
  }

  private static OffsetDateTime ts(String iso) {
    return OffsetDateTime.parse(iso);
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
