package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The pattern endpoints (E17): CRUD, preview, YAML, statistics and series. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PatternApiTest {

  static final Path HOME = tempDir();
  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  private long lsId;

  @BeforeAll
  void seed() throws Exception {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement()) {
      st.execute("INSERT INTO project (encoded_dir) VALUES ('p')");
      st.execute(
          "INSERT INTO session (session_id, project, project_id) SELECT 's1', 'p', id FROM project");
      // 60 'ls' calls, one every hour, every 10th an error; 5 npm calls; 1 Read by a subagent.
      st.execute(
          "INSERT INTO tool_call (tool_use_id, session_id, entry_uuid, tool, input, status,"
              + " is_error, latency_ms, result_bytes, ts) SELECT 'ls' || X, 's1', 'u' || X, 'Bash',"
              + " JSON '{\"command\":\"ls -l /tmp\"}', CASE WHEN MOD(X, 10) = 0 THEN 'ERROR'"
              + " ELSE 'OK' END, MOD(X, 10) = 0, X, 10,"
              + " DATEADD('HOUR', X, TIMESTAMP WITH TIME ZONE '2026-12-01 00:00:00Z')"
              + " FROM SYSTEM_RANGE(1, 60)");
      st.execute(
          "INSERT INTO tool_call (tool_use_id, session_id, tool, input, status, ts)"
              + " SELECT 'npm' || X, 's1', 'Bash', JSON '{\"command\":\"npm run build --x\"}', 'OK',"
              + " TIMESTAMP WITH TIME ZONE '2026-12-02 00:00:00Z' FROM SYSTEM_RANGE(1, 5)");
      st.execute(
          "INSERT INTO tool_call (tool_use_id, session_id, agent_id, tool, input, status, ts)"
              + " VALUES ('r', 's1', 'a1', 'Read', JSON '{\"file_path\":\"/x\"}', 'OK',"
              + " TIMESTAMP WITH TIME ZONE '2026-12-02 00:00:00Z')");
      // The calls bypass ingest, which fills tool_call_sequence for the statistics.
      st.execute(
          "INSERT INTO tool_call_sequence (tool_call_id, seq) SELECT id,"
              + " ROW_NUMBER() OVER (PARTITION BY session_id, agent_id ORDER BY ts, id)"
              + " FROM tool_call");
    }
  }

  @Test
  @Order(1)
  void createMatchesTheStoredCallsInAJob() throws Exception {
    ResponseEntity<String> r =
        send(
            HttpMethod.POST,
            "/patterns",
            "{\"name\":\"ls\",\"group\":\"shell\",\"tool\":\"Bash\",\"syntax\":\"RULE\","
                + "\"expression\":\"Bash(ls*)\"}");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode body = JSON.readTree(r.getBody());
    lsId = body.at("/pattern/id").asLong();
    assertThat(body.at("/pattern/version").asInt()).isEqualTo(1);
    awaitJob(body.get("jobId").asLong());
    assertThat(get("/patterns/" + lsId).get("name").asText()).isEqualTo("ls");
    assertThat(get("/patterns")).hasSize(1);
  }

  @Test
  @Order(2)
  void invalidAndDuplicatePatternsAreProblemDetails() throws Exception {
    ResponseEntity<String> bad =
        send(
            HttpMethod.POST,
            "/patterns",
            "{\"name\":\"bad\",\"tool\":\"Bash\",\"syntax\":\"REGEX\",\"expression\":\"(\"}");
    assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    JsonNode error = JSON.readTree(bad.getBody()).at("/errors/0");
    assertThat(error.get("pattern").asText()).isEqualTo("bad");
    assertThat(error.has("position")).isTrue();

    ResponseEntity<String> dup =
        send(
            HttpMethod.POST,
            "/patterns",
            "{\"name\":\"ls\",\"syntax\":\"GLOB\",\"expression\":\"x\"}");
    assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
  }

  @Test
  @Order(3)
  void previewReturnsTheCountAndAtMostFiftySamples() throws Exception {
    JsonNode p =
        JSON.readTree(
            send(
                    HttpMethod.POST,
                    "/patterns/preview",
                    "{\"syntax\":\"RULE\",\"expression\":\"Bash(ls*)\"}")
                .getBody());
    assertThat(p.get("matches").asInt()).isEqualTo(60);
    assertThat(p.get("toolCalls").asInt()).isEqualTo(65);
    assertThat(p.get("samples")).hasSize(50);
    assertThat(p.at("/samples/0/toolUseId").asText()).isEqualTo("ls60");
  }

  @Test
  @Order(4)
  void toolsAndUnclassifiedCommands() throws Exception {
    assertThat(get("/tools").at("/0/tool").asText()).isEqualTo("Bash");
    assertThat(get("/tools").at("/0/calls").asLong()).isEqualTo(65);
    JsonNode u = get("/patterns/unclassified");
    assertThat(u).hasSize(1);
    assertThat(u.at("/0/command").asText()).isEqualTo("npm run");
    assertThat(u.at("/0/calls").asLong()).isEqualTo(5);
  }

  @Test
  @Order(5)
  void updateBumpsTheVersionAndStartsAJob() throws Exception {
    JsonNode body =
        JSON.readTree(
            send(
                    HttpMethod.PUT,
                    "/patterns/" + lsId,
                    "{\"name\":\"ls\",\"group\":\"shell\",\"tool\":\"Bash\",\"syntax\":\"RULE\","
                        + "\"expression\":\"Bash(ls:*)\"}")
                .getBody());
    assertThat(body.at("/pattern/version").asInt()).isEqualTo(2);
    awaitJob(body.get("jobId").asLong());
  }

  @Test
  @Order(6)
  void statsGroupByWhitelistedColumnsOnly() throws Exception {
    JsonNode page = stats("?groupBy=pattern,project,day", "{}");
    assertThat(page.get("lastRow").asLong()).isEqualTo(3);
    assertThat(page.at("/rows/0/pattern").asText()).isEqualTo("ls");
    assertThat(page.at("/rows/0/patternId").asLong()).isEqualTo(lsId);
    assertThat(page.at("/rows/0/daily")).hasSize(30);

    // Unfiltered by pattern, the daily counts come from pattern_stat_day; a filter that keeps every
    // call forces the fact table. Both must agree, and the days must add up to the calls.
    JsonNode fromDays = stats("?groupBy=pattern", "{}");
    JsonNode fromFacts =
        stats(
            "?groupBy=pattern",
            "{\"filterModel\":{\"tool\":{\"filterType\":\"text\",\"type\":\"contains\","
                + "\"filter\":\"\"}}}");
    assertThat(fromDays.at("/rows/0/daily")).isEqualTo(fromFacts.at("/rows/0/daily"));
    long days = 0;
    for (JsonNode d : fromDays.at("/rows/0/daily")) {
      days += d.asLong();
    }
    assertThat(days).isEqualTo(fromDays.at("/rows/0/calls").asLong());

    JsonNode all =
        stats(
            "?groupBy=group,tool,session,model,agent,week",
            "{\"filterModel\":{\"agent\":{\"filterType\":\"text\",\"type\":\"equals\","
                + "\"filter\":\"main\"}},\"sortModel\":[{\"colId\":\"calls\",\"sort\":\"desc\"}]}");
    assertThat(all.at("/rows/0/group").asText()).isEqualTo("shell");
    assertThat(all.at("/rows/0/calls").asLong()).isEqualTo(60);
    assertThat(all.at("/rows/0/errors").asLong()).isEqualTo(6);
    assertThat(all.at("/rows/0/errorRate").asDouble()).isEqualTo(0.1);
    assertThat(all.at("/rows/0/daily/29").asLong()).isPositive();

    JsonNode none =
        stats(
            "",
            "{\"filterModel\":{\"calls\":{\"filterType\":\"number\",\"type\":\"greaterThan\","
                + "\"filter\":100}}}");
    assertThat(none.get("lastRow").asLong()).isZero();

    for (String bad : new String[] {"?groupBy=latency_ms", "?groupBy=day,day"}) {
      assertThat(send(HttpMethod.POST, "/stats/patterns/query" + bad, "{}").getStatusCode())
          .isEqualTo(HttpStatus.BAD_REQUEST);
    }
    assertThat(
            send(
                    HttpMethod.POST,
                    "/stats/patterns/query",
                    "{\"sortModel\":[{\"colId\":\"nope\",\"sort\":\"asc\"}]}")
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  @Order(7)
  void seriesPerDayAndWeek() throws Exception {
    assertThat(get("/stats/patterns/" + lsId + "/series")).hasSize(3);
    JsonNode week = get("/stats/patterns/" + lsId + "/series?bucket=week");
    assertThat(week.at("/0/bucket").asText()).isEqualTo("2026-11-30");
    assertThat(week.at("/0/calls").asLong()).isEqualTo(60);
    assertThat(week.at("/0/latencyP50").asDouble()).isEqualTo(30.5);
  }

  @Test
  @Order(7)
  void toolCallsFilteredByStatisticsDimensions() throws Exception {
    // The calls below a statistics row: matched calls only, so as many as the row counts.
    String pattern = "\"stats.pattern\":{\"filterType\":\"multi\",\"values\":[\"ls\"]}";
    assertThat(callCount(pattern)).isEqualTo(60);
    // The day of the first row, as the statistics name it, with every other key of that row.
    JsonNode row = stats("?groupBy=pattern,project,group,model,day", "{}").at("/rows/0");
    StringBuilder keys = new StringBuilder(pattern);
    for (String key : new String[] {"project", "group", "model", "day"}) {
      keys.append(",\"stats.")
          .append(key)
          .append("\":{\"filterType\":\"multi\",\"values\":[")
          .append(row.get(key))
          .append("]}");
    }
    assertThat(callCount(keys.toString())).isEqualTo(row.get("calls").asLong()).isLessThan(60);
    assertThat(callCount(pattern + ",\"status\":{\"filterType\":\"multi\",\"values\":[\"ERROR\"]}"))
        .isEqualTo(6);
    assertThat(callCount("\"stats.agent\":{\"filterType\":\"multi\",\"values\":[\"sub\"]}"))
        .isZero();

    assertThat(
            send(
                    HttpMethod.POST,
                    "/extracts/E03/query",
                    "{\"filterModel\":{\"stats.nope\":{\"filterType\":\"multi\",\"values\":[1]}}}")
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            send(HttpMethod.POST, "/extracts/E06/query", "{\"filterModel\":{" + pattern + "}}")
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  private long callCount(String filters) throws IOException {
    ResponseEntity<String> r =
        send(HttpMethod.POST, "/extracts/E03/query", "{\"filterModel\":{" + filters + "}}");
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody()).get("lastRow").asLong();
  }

  @Test
  @Order(8)
  void yamlExportImportsBackUnchanged() throws Exception {
    String yaml = rest.getForObject("/api/v1/patterns/export", String.class);
    assertThat(yaml).contains("Bash(ls:*)");
    JsonNode same = yamlImport("replace", yaml);
    assertThat(same.get("created").asInt() + same.get("updated").asInt()).isZero();
    assertThat(same.get("deleted").asInt()).isZero();
    assertThat(rest.getForObject("/api/v1/patterns/export", String.class)).isEqualTo(yaml);

    JsonNode replaced =
        yamlImport(
            "replace",
            "version: 1\nbuiltinPack: false\npatterns:\n  - name: npm\n    tool: Bash\n"
                + "    syntax: RULE\n    expression: Bash(npm*)\n");
    assertThat(replaced.get("created").asInt()).isEqualTo(1);
    assertThat(replaced.get("deleted").asInt()).isEqualTo(1);
    awaitJob(replaced.get("jobId").asLong());
    assertThat(get("/patterns")).hasSize(1);
    assertThat(stats("", "{}").at("/rows/0/calls").asLong()).isEqualTo(5);

    JsonNode merged = yamlImport("merge", yaml);
    awaitJob(merged.get("jobId").asLong());
    assertThat(get("/patterns")).hasSize(2);
  }

  @Test
  @Order(9)
  void deleteRemovesThePatternAndItsMatches() throws Exception {
    long id = get("/patterns").at("/0/id").asLong();
    ResponseEntity<String> r = send(HttpMethod.DELETE, "/patterns/" + id, null);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    awaitJob(JSON.readTree(r.getBody()).get("jobId").asLong());
    assertThat(send(HttpMethod.GET, "/patterns/" + id, null).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(stats("", "{}").get("lastRow").asLong()).isEqualTo(1);
  }

  @Test
  @Order(10)
  void changingTheMatchModeRematchesEveryPattern() throws Exception {
    assertThat(get("/patterns/match-mode").get("mode").asText()).isEqualTo("FIRST");
    for (String name : new String[] {"npm-one", "npm-two"}) {
      ResponseEntity<String> r =
          send(
              HttpMethod.POST,
              "/patterns",
              "{\"name\":\"" + name + "\",\"syntax\":\"RULE\",\"expression\":\"Bash(npm run:*)\"}");
      awaitJob(JSON.readTree(r.getBody()).get("jobId").asLong());
    }
    assertThat(matchesOf("npm-one")).isEqualTo(5);
    assertThat(matchesOf("npm-two")).isZero();

    awaitJob(setMode("ALL").get("jobId").asLong());
    assertThat(get("/patterns/match-mode").get("mode").asText()).isEqualTo("ALL");
    assertThat(matchesOf("npm-one")).isEqualTo(5);
    assertThat(matchesOf("npm-two")).isEqualTo(5);
    assertThat(setMode("ALL").get("jobId").isNull()).isTrue();

    awaitJob(setMode("FIRST").get("jobId").asLong());
    assertThat(matchesOf("npm-two")).isZero();
  }

  private JsonNode setMode(String mode) throws IOException {
    ResponseEntity<String> r =
        send(HttpMethod.PUT, "/patterns/match-mode", "{\"mode\":\"" + mode + "\"}");
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private long matchesOf(String pattern) throws Exception {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        var rs =
            st.executeQuery(
                "SELECT COUNT(*) FROM tool_call_match m JOIN pattern p ON p.id = m.pattern_id"
                    + " WHERE p.name = '"
                    + pattern
                    + "'")) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private JsonNode stats(String query, String body) throws IOException {
    ResponseEntity<String> r = send(HttpMethod.POST, "/stats/patterns/query" + query, body);
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private JsonNode yamlImport(String mode, String yaml) throws IOException {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.CONTENT_TYPE, "application/yaml;charset=UTF-8");
    ResponseEntity<String> r =
        rest.postForEntity(
            "/api/v1/patterns/import?mode=" + mode, new HttpEntity<>(yaml, headers), String.class);
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private JsonNode get(String path) throws IOException {
    ResponseEntity<String> r = send(HttpMethod.GET, path, null);
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private ResponseEntity<String> send(HttpMethod method, String path, String json) {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.CONTENT_TYPE, "application/json");
    return rest.exchange("/api/v1" + path, method, new HttpEntity<>(json, headers), String.class);
  }

  private void awaitJob(long id) throws Exception {
    for (int i = 0; i < 200; i++) {
      JsonNode job = get("/jobs/" + id);
      String state = job.get("state").asText();
      if (state.equals("SUCCEEDED")) {
        return;
      }
      assertThat(state).as(job.toString()).isNotEqualTo("FAILED");
      Thread.sleep(50);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  private static Path tempDir() {
    try {
      return Files.createTempDirectory("ccsa-pattern-api");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
