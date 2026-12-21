package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MainTest {
  @Test
  void versionExitsZero() {
    assertThat(Main.run("--version")).isZero();
  }

  @Test
  void toolName() {
    assertThat(Main.toolName()).isEqualTo("ccsa");
  }
}
