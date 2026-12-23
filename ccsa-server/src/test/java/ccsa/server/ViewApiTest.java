package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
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

/** The saved grid views: CRUD, the single default per grid, and errors. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ViewApiTest {

  static final Path HOME = tempDir();
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Column state with explicit nulls, which must survive: a null sort clears a sort. */
  private static final String STATE =
      "{\"columnState\":[{\"colId\":\"tool\",\"width\":333,\"hide\":false,\"sort\":\"asc\","
          + "\"sortIndex\":0},{\"colId\":\"ts\",\"hide\":true,\"sort\":null,\"pinned\":null}],"
          + "\"filterModel\":{\"tool\":{\"filterType\":\"text\",\"type\":\"contains\","
          + "\"filter\":\"ea\"}},\"groupBy\":[\"tool\",\"status\"]}";

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;

  @Test
  void savesListsRenamesAndDeletesViews() throws Exception {
    ResponseEntity<String> created = send(HttpMethod.POST, "", body("g1", "beta", true));
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    long beta = JSON.readTree(created.getBody()).get("id").asLong();
    long alpha =
        JSON.readTree(send(HttpMethod.POST, "", body("g1", "Alpha", true)).getBody())
            .get("id")
            .asLong();
    send(HttpMethod.POST, "", body("g2", "beta", false));

    JsonNode views = list("g1");
    assertThat(views.findValuesAsText("name")).containsExactly("Alpha", "beta");
    // The newer default replaced the older one.
    assertThat(views.findValuesAsText("isDefault")).containsExactly("true", "false");
    assertThat(views.get(1).get("state")).isEqualTo(JSON.readTree(STATE));

    ResponseEntity<String> renamed = send(HttpMethod.PUT, "/" + beta, body("x", "gamma", true));
    assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(JSON.readTree(renamed.getBody()).get("gridId").asText()).isEqualTo("g1");
    assertThat(list("g1").findValuesAsText("isDefault")).containsExactly("false", "true");

    assertThat(send(HttpMethod.DELETE, "/" + alpha, null).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(list("g1").findValuesAsText("name")).containsExactly("gamma");
    assertThat(list("g2")).hasSize(1);
  }

  @Test
  void rejectsDuplicateNamesBadInputAndUnknownIds() throws Exception {
    send(HttpMethod.POST, "", body("g3", "one", false));
    String two = send(HttpMethod.POST, "", body("g3", "two", false)).getBody();
    long id = JSON.readTree(two).get("id").asLong();

    assertThat(send(HttpMethod.POST, "", body("g3", "one", false)).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(send(HttpMethod.PUT, "/" + id, body("g3", "one", false)).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(send(HttpMethod.POST, "", body("g3", "  ", false)).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(send(HttpMethod.POST, "", "{\"gridId\":\"g3\",\"name\":\"n\"}").getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(send(HttpMethod.PUT, "/999999", body("g3", "x", false)).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(send(HttpMethod.DELETE, "/999999", null).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  private static String body(String gridId, String name, boolean isDefault) {
    return "{\"gridId\":\"%s\",\"name\":\"%s\",\"isDefault\":%s,\"state\":%s}"
        .formatted(gridId, name, isDefault, STATE);
  }

  private JsonNode list(String gridId) throws IOException {
    return JSON.readTree(send(HttpMethod.GET, "?gridId=" + gridId, null).getBody());
  }

  private ResponseEntity<String> send(HttpMethod method, String path, String body) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(
        "/api/v1/views" + path, method, new HttpEntity<>(body, headers), String.class);
  }

  private static Path tempDir() {
    try {
      return Files.createTempDirectory("ccsa-views");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
