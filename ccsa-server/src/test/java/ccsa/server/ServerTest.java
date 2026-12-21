package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ServerTest {
  @Test
  void defaultPort() {
    assertThat(Server.DEFAULT_PORT).isEqualTo(7878);
  }
}
