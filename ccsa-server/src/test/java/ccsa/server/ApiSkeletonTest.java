package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.server.jobs.Job;
import ccsa.server.jobs.JobService;
import ccsa.server.jobs.JobState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The server on a random loopback port with a temporary H2 file: no token is required. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ApiSkeletonTest {

  static final Path HOME = tempHome();

  @DynamicPropertySource
  static void home(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired JobService jobs;

  @Test
  void healthIsUp() {
    ResponseEntity<String> r = rest.getForEntity("/actuator/health", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody()).contains("\"status\":\"UP\"");
  }

  @Test
  void openApiDocumentIsServed() {
    ResponseEntity<String> r = rest.getForEntity("/v3/api-docs", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getBody()).contains("\"openapi\"").contains("getJob");
    // The generated UI client reads a */* response as a Blob.
    assertThat(r.getBody()).doesNotContain("\"*/*\"");
  }

  @Test
  void badRequestIsProblemDetails() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/jobs/not-a-number", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(contentType(r)).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(r.getBody()).contains("\"status\":400");
  }

  @Test
  void unknownJobIsNotFound() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/jobs/" + Long.MAX_VALUE, String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(contentType(r)).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
  }

  private static String contentType(ResponseEntity<?> r) {
    return r.getHeaders().getContentType() == null
        ? ""
        : r.getHeaders().getContentType().toString();
  }

  @Test
  void clientRouteGetsIndexHtmlButUnknownApiPathDoesNot() {
    ResponseEntity<String> route = rest.getForEntity("/sessions/abc", String.class);
    assertThat(route.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(route.getBody()).contains("ccsa-ui");

    ResponseEntity<String> api = rest.getForEntity("/api/v1/nope", String.class);
    assertThat(api.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(api.getBody()).doesNotContain("ccsa-ui");
  }

  @Test
  void jobRunsAndReportsProgress() throws Exception {
    Job job = jobs.submit("test", p -> p.update(1, 2));
    Job done = awaitTerminal(job.id());

    assertThat(done.state()).isEqualTo(JobState.SUCCEEDED);
    assertThat(done.progress()).isEqualTo(1);
    assertThat(done.total()).isEqualTo(2);
    assertThat(done.finished()).isNotNull();

    ResponseEntity<String> events =
        rest.getForEntity("/api/v1/jobs/" + job.id() + "/events", String.class);
    assertThat(events.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(events.getBody()).contains("SUCCEEDED");
  }

  @Test
  void failingJobIsRecordedAsFailed() throws Exception {
    Job job =
        jobs.submit(
            "test",
            p -> {
              throw new IOException("boom");
            });
    Job done = awaitTerminal(job.id());
    assertThat(done.state()).isEqualTo(JobState.FAILED);
    assertThat(done.error()).contains("boom");
  }

  Job awaitTerminal(long id) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() < deadline) {
      Job job = jobs.find(id).orElseThrow();
      if (job.isTerminal()) {
        return job;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  static Path tempHome() {
    try {
      return Files.createTempDirectory("ccsa-server-test");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
