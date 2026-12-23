package ccsa.server;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Bound to loopback: foreign Host names and foreign origins of writes are refused. */
@SpringBootTest(properties = "ccsa.allowed-hosts=ccsa.internal")
@AutoConfigureMockMvc
class HostOriginTest {

  @DynamicPropertySource
  static void home(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> ApiSkeletonTest.tempHome().toString());
  }

  @Autowired MockMvc mvc;

  private static MockHttpServletRequestBuilder named(
      MockHttpServletRequestBuilder request, String host) {
    return request.with(
        r -> {
          r.setServerName(host);
          return r;
        });
  }

  @Test
  void foreignHostIsForbidden() throws Exception {
    mvc.perform(named(get("/api/v1/jobs/1"), "evil.example")).andExpect(status().isForbidden());
    mvc.perform(named(get("/api/v1/jobs/1"), "127.0.0.1")).andExpect(status().isNotFound());
    mvc.perform(named(get("/api/v1/jobs/1"), "ccsa.internal")).andExpect(status().isNotFound());
  }

  @Test
  void foreignOriginCannotWrite() throws Exception {
    mvc.perform(post("/api/v1/nothing").header("Origin", "http://evil.example"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/v1/nothing").header("Origin", "null")).andExpect(status().isForbidden());
  }

  @Test
  void ownPagesAndTheDevServerCanWrite() throws Exception {
    mvc.perform(
            post("/api/v1/nothing")
                .header("Host", "localhost:7878")
                .header("Origin", "http://localhost:7878"))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/nothing").header("Origin", "http://localhost:4200"))
        .andExpect(status().isNotFound());
  }
}
