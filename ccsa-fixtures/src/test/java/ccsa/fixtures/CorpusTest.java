package ccsa.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CorpusTest {
  @Test
  void corpusRootExists() {
    assertThat(Corpus.rootPath()).isDirectory();
  }
}
