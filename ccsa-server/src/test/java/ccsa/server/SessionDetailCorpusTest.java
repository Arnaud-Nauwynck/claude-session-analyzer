package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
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
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Every request of the Session detail screen, against one indexed session of the corpus. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SessionDetailCorpusTest {

  static final Path CONFIG_DIR =
      Path.of("../ccsa-fixtures/src/test/resources/corpus/real-07-1159a48f/claude")
          .toAbsolutePath()
          .normalize();
  static final String SESSION = "1159a48f-75ac-4887-8711-ea48cec27562";
  static final Path HOME = tempHome();

  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void index() throws Exception {
    ExtractContext ctx =
        ExtractContext.of(
            System.getProperty("user.home"),
            CONFIG_DIR.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    new Indexer(db, ExtractorRegistry.load(), ctx, 1).index(CONFIG_DIR, false, line -> {});
  }

  @Test
  void headerAndEveryGridTabHaveData() throws IOException {
    JsonNode detail = get("");
    assertThat(detail.get("session").get("sessionId").asText()).isEqualTo(SESSION);
    for (String extract : List.of("E02", "E03", "E06", "E07", "E09", "E10", "E11", "E18")) {
      assertThat(detail.get("rowCounts").has(extract)).as(extract).isTrue();
      assertThat(get("/extracts/" + extract).get("rows").size())
          .as(extract)
          .isEqualTo(detail.get("rowCounts").get(extract).asInt());
    }
  }

  @Test
  void timelinePagesThroughTheWholeConversation() throws IOException {
    List<JsonNode> items = new ArrayList<>();
    String cursor = "";
    do {
      JsonNode page = get("/timeline?conversation=true&limit=20" + cursor);
      page.get("items").forEach(items::add);
      cursor =
          page.get("nextCursor").isNull() ? null : "&cursor=" + page.get("nextCursor").asText();
    } while (cursor != null);

    assertThat(items)
        .extracting(i -> i.get("kind").asText())
        .contains("prompt", "assistant_text", "tool_call");
    assertThat(items).allMatch(i -> i.get("agentId").isNull());

    String uuid = items.get(0).get("entryUuid").asText();
    assertThat(get("/entries/" + uuid).get("uuid").asText()).isEqualTo(uuid);
  }

  @Test
  void digestComesAsMarkdownAndJson() throws IOException {
    assertThat(body("/digest?format=md")).startsWith("#");
    assertThat(get("/digest?format=json").isObject()).isTrue();
  }

  private JsonNode get(String path) throws IOException {
    return JSON.readTree(body(path));
  }

  private String body(String path) {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/sessions/" + SESSION + path, String.class);
    assertThat(r.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
    return r.getBody();
  }

  private static Path tempHome() {
    try {
      return Files.createTempDirectory("ccsa-session-detail-test");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
