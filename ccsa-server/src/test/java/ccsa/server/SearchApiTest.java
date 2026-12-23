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
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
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

/** {@code GET /search} over one indexed session of the corpus. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchApiTest {

  static final Path CONFIG_DIR =
      Path.of("../ccsa-fixtures/src/test/resources/corpus/real-07-1159a48f/claude")
          .toAbsolutePath()
          .normalize();
  static final Path HOME = tempHome();

  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void index() {
    index(false);
  }

  @Test
  void aWordOfAPromptFindsItsEntryAndReindexingDoesNotDuplicateHits() throws Exception {
    String entryUuid;
    String word;
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT entry_uuid, text FROM prompt WHERE agent_id IS NULL AND NOT is_meta"
                    + " AND NOT is_command ORDER BY ts LIMIT 1")) {
      assertThat(rs.next()).isTrue();
      entryUuid = rs.getString(1);
      word =
          Arrays.stream(rs.getString(2).split("[^A-Za-z]+"))
              .max(Comparator.comparingInt(String::length))
              .orElseThrow();
    }

    JsonNode first = search("?q=" + word + "&endRow=1000");
    assertThat(first.get("rows"))
        .anySatisfy(
            hit -> {
              assertThat(hit.get("kind").asText()).isEqualTo("PROMPT");
              assertThat(hit.get("entryUuid").asText()).isEqualTo(entryUuid);
              assertThat(hit.get("snippet").asText()).containsIgnoringCase("<mark>" + word);
            });
    assertThat(first.get("lastRow").asInt()).isEqualTo(first.get("rows").size());

    index(true);

    assertThat(search("?q=" + word + "&endRow=1000")).isEqualTo(first);
  }

  @Test
  void filtersAndRejectsBadRanges() throws IOException {
    assertThat(search("?q=the&project=no-such-project").get("lastRow").asInt()).isZero();
    assertThat(search("?q=the&to=2000-01-01").get("lastRow").asInt()).isZero();
    assertThat(
            rest.getForEntity("/api/v1/search?q=the&startRow=5&endRow=5", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(rest.getForEntity("/v3/api-docs", String.class).getBody())
        .contains("/api/v1/search");
  }

  private void index(boolean rebuild) {
    ExtractContext ctx =
        ExtractContext.of(
            System.getProperty("user.home"),
            CONFIG_DIR.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    try {
      new Indexer(db, ExtractorRegistry.load(), ctx, 1).index(CONFIG_DIR, rebuild, line -> {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private JsonNode search(String query) throws IOException {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/search" + query, String.class);
    assertThat(r.getStatusCode()).as(query).isEqualTo(HttpStatus.OK);
    return JSON.readTree(r.getBody());
  }

  private static Path tempHome() {
    try {
      return Files.createTempDirectory("ccsa-search-test");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
