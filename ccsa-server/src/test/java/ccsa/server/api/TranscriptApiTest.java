package ccsa.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The endpoints reading transcripts, with a Claude config directory set by property only. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TranscriptApiTest {

  static final String SESSION = "7d1f0000-0000-4000-8000-000000000001";
  static final Path ROOT = tempRoot();
  static final Path CONFIG_DIR = ROOT.resolve("claude-conf");
  static final Path TRANSCRIPT = CONFIG_DIR.resolve("projects/-work-demo/" + SESSION + ".jsonl");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> ROOT.resolve("home").toString());
    registry.add("ccsa.config-dir", CONFIG_DIR::toString);
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;
  @Autowired TranscriptService transcripts;

  @BeforeAll
  void index() throws Exception {
    Files.createDirectories(TRANSCRIPT.getParent());
    String settings = CONFIG_DIR.resolve("settings.json").toString();
    write(
        entry("user", "u1", 0, "{\"role\":\"user\",\"content\":\"=HYPERLINK(1)\"}"),
        entry(
            "assistant",
            "a1",
            1,
            "{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"id\":\"t1\","
                + "\"name\":\"Write\",\"input\":{\"file_path\":\""
                + settings
                + "\",\"content\":\"{}\"}}]}"),
        entry(
            "user",
            "u2",
            2,
            "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t1\","
                + "\"content\":\"ok\"}]}"));
    ExtractContext ctx =
        ExtractContext.of(
            System.getProperty("user.home"),
            CONFIG_DIR.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    new Indexer(db, ExtractorRegistry.load(), ctx, 1).index(CONFIG_DIR, false, line -> {});
  }

  @Test
  void digestClassifiesTheConfiguredDirectoryAsClaude() {
    assertThat(body("/digest")).contains("(claude)").doesNotContain("(external)");
  }

  @Test
  void csvExportNeutralisesFormulas() {
    assertThat(body("/timeline/export")).contains(",'=HYPERLINK(1),").doesNotContain(",=HYPER");
  }

  @Test
  void parsedSessionIsReusedUntilItsFileChanges() throws IOException {
    var first = transcripts.session(SESSION).orElseThrow();
    assertThat(transcripts.session(SESSION).orElseThrow()).isSameAs(first);
    assertThat(body("/timeline?conversation=true")).doesNotContain("all done");

    write(
        entry(
            "assistant",
            "a2",
            3,
            "{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"all done\"}]}"));

    assertThat(body("/timeline?conversation=true")).contains("all done");
    assertThat(body("/entries/a2")).contains("all done");
  }

  private String body(String path) {
    return rest.getForObject("/api/v1/sessions/" + SESSION + path, String.class);
  }

  private static String entry(String type, String uuid, int second, String message) {
    return "{\"type\":\""
        + type
        + "\",\"uuid\":\""
        + uuid
        + "\",\"sessionId\":\""
        + SESSION
        + "\",\"cwd\":\"/work/demo\",\"timestamp\":\"2026-12-20T10:00:0"
        + second
        + "Z\",\"message\":"
        + message
        + "}";
  }

  private static void write(String... lines) throws IOException {
    Files.writeString(
        TRANSCRIPT,
        String.join("\n", lines) + "\n",
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
  }

  private static Path tempRoot() {
    try {
      return Files.createTempDirectory("ccsa-transcript-api");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
