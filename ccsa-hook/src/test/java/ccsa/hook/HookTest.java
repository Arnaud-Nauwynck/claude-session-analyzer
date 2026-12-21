package ccsa.hook;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HookTest {
  @Test
  void alwaysExitsZero() {
    assertThat(Hook.exitCode()).isZero();
  }
}
