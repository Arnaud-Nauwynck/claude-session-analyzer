package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The Files endpoints (E18) and the file rules, over an indexed fixture project. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FilesApiTest {

  static final Path HOME = tempDir("ccsa-files-home");
  static final Path CONFIG = tempDir("ccsa-files-config");
  private static final String PROJECT = "-work-filesdemo";
  private static final ObjectMapper JSON = new ObjectMapper();

  /** The counters that the rollup and the filtered query must agree on. */
  private static final List<String> COUNTERS =
      List.of(
          "scanned",
          "read",
          "written",
          "deleted",
          "events",
          "scannedFiles",
          "readFiles",
          "writtenFiles",
          "files",
          "linesRead",
          "linesAdded",
          "linesRemoved",
          "sessions",
          "firstAccess",
          "lastAccess");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void index() throws Exception {
    Path project = Files.createDirectories(CONFIG.resolve("projects").resolve(PROJECT));
    Log main = new Log("f1", null, "main", 1);
    main.prompt("please look around");
    main.call(
        "t-write",
        "Write",
        "{\"file_path\":\"/work/filesdemo/src/a/X.java\",\"content\":\"a\\nb\"}",
        "ok",
        "I will write X");
    main.call("t-read", "Read", "{\"file_path\":\"/work/filesdemo/src/a/X.java\"}", "a\nb", null);
    main.call(
        "t-grep",
        "Grep",
        "{\"pattern\":\"x\",\"output_mode\":\"files_with_matches\"}",
        "src/a/X.java\nsrc/b/Y.java",
        null);
    main.call("t-cat", "Bash", "{\"command\":\"cat README.md\"}", "hello", null);
    main.call("t-tool", "Bash", "{\"command\":\"mytool cfg/a.yaml\"}", "done", null);
    Files.write(project.resolve("f1.jsonl"), main.lines);

    Log sub = new Log("f1", "s1", "main", 1);
    sub.call("t-sub", "Read", "{\"file_path\":\"/work/filesdemo/src/b/Y.java\"}", "y", null);
    Path subagents = Files.createDirectories(project.resolve("f1").resolve("subagents"));
    Files.write(subagents.resolve("agent-s1.jsonl"), sub.lines);

    Log other = new Log("f2", null, "feature", 9);
    other.prompt("read the other file");
    other.call("t-other", "Read", "{\"file_path\":\"/work/filesdemo/src/b/Y.java\"}", "y", null);
    Files.write(project.resolve("f2.jsonl"), other.lines);

    ExtractContext ctx =
        ExtractContext.of(
            "/home/nobody",
            "/home/nobody/.claude",
            cwd -> "/work/filesdemo",
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    Indexer.Report report =
        new Indexer(db, ExtractorRegistry.load(), ctx).index(CONFIG, false, line -> {});
    assertThat(report.errors()).isEmpty();
  }

  @Test
  @Order(1)
  void treeRootTotalsAreTheProjectTotals() throws Exception {
    JsonNode roots = post("/files/tree?project=" + PROJECT, null);
    assertThat(roots).hasSize(1);
    JsonNode root = roots.get(0);
    assertThat(root.get("path").asText()).isEqualTo(".");
    assertThat(root.get("events").asLong()).isEqualTo(count("SELECT COUNT(*) FROM file_event"));
    assertThat(root.get("files").asLong())
        .isEqualTo(count("SELECT COUNT(DISTINCT path_id) FROM file_event"));
    assertThat(root.get("sessions").asLong()).isEqualTo(2);
    assertThat(root.get("written").asLong()).isEqualTo(1);
    assertThat(root.get("linesAdded").asLong()).isEqualTo(2);
  }

  @Test
  @Order(2)
  void aFilterThatKeepsEverythingGivesTheUnfilteredTree() throws Exception {
    JsonNode unfiltered = post("/files/tree?depth=5", null);
    // A date range around all events goes through file_event instead of the rollup.
    JsonNode filtered = post("/files/tree?depth=5&from=2000-01-01&to=2100-01-01", null);
    assertThat(unfiltered.size()).isGreaterThan(4);
    assertThat(counters(filtered)).isEqualTo(counters(unfiltered));
  }

  @Test
  @Order(3)
  void filtersNarrowTheTree() throws Exception {
    assertThat(root("?branch=feature").get("events").asLong()).isEqualTo(1);
    assertThat(root("?session=f2").get("sessions").asLong()).isEqualTo(1);
    long all = root("").get("events").asLong();
    assertThat(root("?includeSubagents=false").get("events").asLong()).isEqualTo(all - 1);
    assertThat(root("?source=tool").get("events").asLong()).isEqualTo(all - 1);
    assertThat(post("/files/tree?from=2100-01-01", null)).isEmpty();
  }

  @Test
  @Order(4)
  void messagesGroupTheFilesOfOneCall() throws Exception {
    long src = id("src");
    JsonNode page = post("/files/" + src + "/messages/query?kind=scanned", "{}");
    assertThat(page.get("lastRow").asLong()).isEqualTo(1);
    JsonNode row = page.at("/rows/0");
    assertThat(row.get("toolUseId").asText()).isEqualTo("t-grep");
    assertThat(row.get("filesHit").asLong()).isEqualTo(2);
    assertThat(row.get("targetPath").asText()).isEqualTo("a/X.java");

    JsonNode all =
        post(
            "/files/" + src + "/messages/query",
            "{\"sortModel\":[{\"colId\":\"ts\",\"sort\":\"asc\"}]}");
    assertThat(all.get("lastRow").asLong()).isEqualTo(5);
    // This node only: no call targeted the directory itself.
    assertThat(post("/files/" + src + "/messages/query?scope=node", "{}").get("rows")).isEmpty();
  }

  @Test
  @Order(5)
  void flatQuerySummarySeriesAndSessions() throws Exception {
    JsonNode hot = post("/files/query", "{\"sortModel\":[{\"colId\":\"read\",\"sort\":\"desc\"}]}");
    assertThat(hot.at("/rows/0/path").asText()).isEqualTo("src/b/Y.java");
    assertThat(hot.at("/rows/0/read").asLong()).isEqualTo(2);
    JsonNode dirs = post("/files/query?type=dir&under=" + id("src"), "{}");
    assertThat(dirs.get("lastRow").asLong()).isEqualTo(2);

    long src = id("src");
    JsonNode summary = get("/files/" + src + "/summary");
    assertThat(summary.at("/counters/writtenFiles").asLong()).isEqualTo(1);
    assertThat(summary.at("/counters/scannedFiles").asLong()).isEqualTo(2);
    assertThat(summary.at("/counters/scannedOnlyFiles").asLong()).isZero();
    assertThat(summary.at("/counters/readBeforeWriteRatio").asDouble()).isZero();
    assertThat(summary.at("/breadcrumb/1/name").asText()).isEqualTo("src");

    JsonNode series = get("/files/" + src + "/series?bucket=day");
    assertThat(series).hasSize(2);
    assertThat(series.at("/0/bucket").asText()).isEqualTo("2026-01-01");
    assertThat(get("/files/" + src + "/series?bucket=week")).hasSize(2);

    JsonNode sessions = get("/files/" + src + "/sessions");
    assertThat(sessions).hasSize(2);
    assertThat(sessions.at("/0/sessionId").asText()).isEqualTo("f2");
    assertThat(sessions.at("/0/read").asLong()).isEqualTo(1);
  }

  @Test
  @Order(6)
  void contextReadsThePromptTextAndResultOfACall() throws Exception {
    JsonNode c = get("/files/" + id("src") + "/messages/t-write/context");
    assertThat(c.get("prompt").asText()).isEqualTo("please look around");
    assertThat(c.get("assistantText").asText()).isEqualTo("I will write X");
    assertThat(c.get("resultHead").asText()).isEqualTo("ok");
    assertThat(c.get("resultTruncated").asBoolean()).isFalse();
    assertThat(status(HttpMethod.GET, "/files/" + id("src") + "/messages/t-cat/context", null))
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  @Order(7)
  void badRequestsAreRejected() {
    assertThat(status(HttpMethod.GET, "/files/999999/summary", null))
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(status(HttpMethod.POST, "/files/tree?from=yesterday", null))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(status(HttpMethod.POST, "/files/tree?depth=0", null))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            status(
                HttpMethod.POST,
                "/files/query",
                "{\"sortModel\":[{\"colId\":\"nope\",\"sort\":\"asc\"}]}"))
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(status(HttpMethod.POST, "/file-rules", "{\"pattern\":\"Bash(x)\"}"))
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  @Order(8)
  void fileRuleIsPreviewedAppliedAndRemoved() throws Exception {
    String rule = "{\"pattern\":\"Bash(mytool*)\",\"kind\":\"read\",\"from\":\"command-args\"}";
    JsonNode preview = post("/file-rules/preview", rule);
    assertThat(preview.get("matches").asInt()).isEqualTo(1);
    assertThat(preview.at("/samples/0/files/0/path").asText()).isEqualTo("cfg/a.yaml");
    long before = root("").get("read").asLong();

    ResponseEntity<String> created = send(HttpMethod.POST, "/file-rules", rule);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode body = JSON.readTree(created.getBody());
    awaitJob(body.get("jobId").asLong());
    assertThat(root("").get("read").asLong()).isEqualTo(before + 1);
    assertThat(get("/file-rules")).hasSize(1);

    // A later index run applies the stored rule too.
    ExtractContext ctx =
        ExtractContext.of(
            "/home/nobody",
            "/home/nobody/.claude",
            cwd -> "/work/filesdemo",
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    new Indexer(db, ExtractorRegistry.load(), ctx).index(CONFIG, true, line -> {});
    assertThat(root("").get("read").asLong()).isEqualTo(before + 1);

    long id = body.at("/rule/id").asLong();
    ResponseEntity<String> deleted = send(HttpMethod.DELETE, "/file-rules/" + id, null);
    assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    awaitJob(JSON.readTree(deleted.getBody()).get("jobId").asLong());
    assertThat(root("").get("read").asLong()).isEqualTo(before);
    assertThat(get("/file-rules")).isEmpty();
  }

  @Test
  @Order(9)
  void digestOfASessionReflectsTheStoredFileRules() throws Exception {
    // The digest lists modified files only (reads are not listed), so the rule writes. A
    // command-args rule is heuristic: the digest hides it from filesChanged and counts it instead.
    String rule = "{\"pattern\":\"Bash(mytool*)\",\"kind\":\"written\",\"from\":\"command-args\"}";
    String digestUrl = "/sessions/f1/digest?format=json";
    long before = heuristicOnlyFilesHidden(digestUrl);

    ResponseEntity<String> created = send(HttpMethod.POST, "/file-rules", rule);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    long id = JSON.readTree(created.getBody()).at("/rule/id").asLong();
    awaitJob(JSON.readTree(created.getBody()).get("jobId").asLong());
    assertThat(heuristicOnlyFilesHidden(digestUrl)).isEqualTo(before + 1);

    ResponseEntity<String> deleted = send(HttpMethod.DELETE, "/file-rules/" + id, null);
    awaitJob(JSON.readTree(deleted.getBody()).get("jobId").asLong());
    assertThat(heuristicOnlyFilesHidden(digestUrl)).isEqualTo(before);
  }

  private long heuristicOnlyFilesHidden(String url) throws IOException {
    return get(url).get("heuristicOnlyFilesHidden").asLong();
  }

  /** The counters of tree rows, keyed by path. */
  private static Map<String, List<String>> counters(JsonNode rows) {
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (JsonNode row : rows) {
      out.put(
          row.get("path").asText(),
          COUNTERS.stream().map(n -> row.path(n).asText("missing")).toList());
    }
    return out;
  }

  private JsonNode root(String query) throws IOException {
    return post("/files/tree" + query, null).get(0);
  }

  private long id(String relPath) {
    return count("SELECT id FROM path WHERE rel_path = '" + relPath + "'");
  }

  private long count(String sql) {
    try (var c = db.dataSource().getConnection();
        var st = c.createStatement();
        var rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private void awaitJob(long id) throws Exception {
    for (int i = 0; i < 200; i++) {
      String state = get("/jobs/" + id).get("state").asText();
      if (state.equals("SUCCEEDED")) {
        return;
      }
      assertThat(state).isNotEqualTo("FAILED");
      Thread.sleep(50);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  private JsonNode get(String url) throws IOException {
    ResponseEntity<String> r = send(HttpMethod.GET, url, null);
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private JsonNode post(String url, String body) throws IOException {
    ResponseEntity<String> r = send(HttpMethod.POST, url, body);
    assertThat(r.getStatusCode()).as(r.getBody()).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private Object status(HttpMethod method, String url, String body) {
    return send(method, url, body).getStatusCode();
  }

  private ResponseEntity<String> send(HttpMethod method, String url, String body) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange("/api/v1" + url, method, new HttpEntity<>(body, headers), String.class);
  }

  /** The JSONL lines of one agent of a session. */
  private static final class Log {
    final List<String> lines = new ArrayList<>();
    private final String session;
    private final String agent;
    private final String branch;
    private final int day;
    private int n;
    private String parent;

    Log(String session, String agent, String branch, int day) {
      this.session = session;
      this.agent = agent;
      this.branch = branch;
      this.day = day;
    }

    void prompt(String text) throws IOException {
      add("user", Map.of("role", "user", "content", text));
    }

    void call(String id, String tool, String input, String result, String text) throws IOException {
      String message = "msg-" + id;
      if (text != null) {
        add("assistant", assistant(message, Map.of("type", "text", "text", text)));
      }
      add(
          "assistant",
          assistant(
              message,
              Map.of("type", "tool_use", "id", id, "name", tool, "input", JSON.readTree(input))));
      add(
          "user",
          Map.of(
              "role",
              "user",
              "content",
              List.of(Map.of("type", "tool_result", "tool_use_id", id, "content", result))));
    }

    private static Map<String, Object> assistant(String id, Map<String, Object> block) {
      return Map.of(
          "role", "assistant", "id", id, "model", "claude-test", "content", List.of(block));
    }

    private void add(String type, Map<String, Object> message) throws IOException {
      String uuid = session + "-" + (agent == null ? "" : agent + "-") + (++n);
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("type", type);
      entry.put("uuid", uuid);
      entry.put("parentUuid", parent);
      entry.put("sessionId", session);
      entry.put("cwd", "/work/filesdemo");
      entry.put("gitBranch", branch);
      entry.put("version", "2.0.1");
      entry.put("timestamp", String.format("2026-01-%02dT10:00:%02dZ", day, n));
      if (agent != null) {
        entry.put("isSidechain", true);
        entry.put("agentId", agent);
      }
      entry.put("message", message);
      lines.add(JSON.writeValueAsString(entry));
      parent = uuid;
    }
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
