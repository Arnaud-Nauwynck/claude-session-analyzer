package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.drift.DriftReport;
import ccsa.core.drift.DriftScanner;
import ccsa.fixtures.Corpus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The real redacted sessions must show no unacknowledged drift, so the nightly drift job stays
 * green on them. Synthetic fixtures (syn-*) are excluded: they exist to exercise drift.
 */
class DriftRealCorpusTest {

  @Test
  void realCorpusHasNoUnacknowledgedDrift() throws Exception {
    Path root = Corpus.rootPath();
    DriftReport all = new DriftReport();
    try (Stream<Path> fixtures = Files.list(root)) {
      for (Path fixture :
          fixtures.filter(p -> p.getFileName().toString().startsWith("real-")).sorted().toList()) {
        Path claude = fixture.resolve("claude");
        if (Files.isDirectory(claude.resolve("projects"))) {
          all = all.merge(DriftScanner.scan(claude));
        }
      }
    }
    assertThat(all.files()).isPositive();
    assertThat(all.hasDrift())
        .as("unacknowledged drift in real corpus:%n%s", all.renderText(root))
        .isFalse();
  }
}
