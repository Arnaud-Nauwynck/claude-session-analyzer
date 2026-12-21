package ccsa.core;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.fixtures.Corpus;
import org.junit.jupiter.api.Test;

class CcsaTest {
  @Test
  void nameIsCcsa() {
    assertThat(Ccsa.name()).isEqualTo("ccsa");
  }

  @Test
  void fixturesTestJarIsOnTheClasspath() {
    assertThat(Corpus.root()).isNotNull();
  }
}
