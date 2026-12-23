package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Bound to a non-loopback address: the API requires the configured bearer token. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {"server.address=0.0.0.0", "ccsa.token=secret-token"})
class NonLoopbackTokenTest {

  @DynamicPropertySource
  static void home(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> ApiSkeletonTest.tempHome().toString());
  }

  @Autowired TestRestTemplate rest;

  @LocalServerPort int port;

  @Test
  void apiWithoutTokenIsUnauthorized() {
    ResponseEntity<String> r = rest.getForEntity("/api/v1/jobs/1", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(r.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
    assertThat(r.getBody()).contains("\"status\":401");
  }

  @Test
  void apiWithWrongTokenIsUnauthorized() {
    ResponseEntity<String> r = exchange("/api/v1/jobs/1", "Bearer wrong");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void apiWithRightTokenPassesTheFilter() {
    ResponseEntity<String> r = exchange("/api/v1/jobs/1", "Bearer secret-token");
    // no such job: the request got past the filter and reached the controller
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void apiDocsRequireTheToken() {
    assertThat(rest.getForEntity("/v3/api-docs", String.class).getStatusCode())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void healthStaysOpen() {
    assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/%61pi/v1/jobs/1",
        "/api;x=1/v1/jobs/1",
        "/api/v1;x=1/jobs/1",
        "//api/v1/jobs/1",
        "/x/../api/v1/jobs/1",
        "/%76%33/api-docs",
        "/%61ctuator/metrics",
        "/actuator/health/../metrics"
      })
  void disguisedPathsStillRequireTheToken(String path) {
    // a URI object, so that TestRestTemplate does not encode the path again
    URI uri = URI.create("http://127.0.0.1:" + port + path);
    ResponseEntity<String> r = rest.getForEntity(uri, String.class);
    // Tomcat itself may refuse a path as malformed; what matters is that nothing is answered
    assertThat(r.getStatusCode()).isIn(HttpStatus.UNAUTHORIZED, HttpStatus.BAD_REQUEST);
  }

  private ResponseEntity<String> exchange(String path, String authorization) {
    HttpHeaders headers = new HttpHeaders();
    headers.set(HttpHeaders.AUTHORIZATION, authorization);
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }
}
