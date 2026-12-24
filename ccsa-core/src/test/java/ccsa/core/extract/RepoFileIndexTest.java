package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The bounds of the repository file index. */
class RepoFileIndexTest {

  @TempDir Path dir;

  @Test
  void theHomeDirectoryAndTheRootAreNotWalked() throws IOException {
    Files.createFile(dir.resolve("a"));

    assertThat(RepoFileIndex.of(dir.toString(), dir.toString(), 100, Duration.ofSeconds(5)))
        .isEmpty();
    assertThat(RepoFileIndex.of("/")).isEmpty();
  }

  @Test
  void theWalkStopsAtTheLimits() throws IOException {
    for (int i = 0; i < 20; i++) {
      Files.createFile(dir.resolve("f" + i));
    }

    assertThat(RepoFileIndex.of(dir.toString(), null, 5, Duration.ofSeconds(5))).hasSize(5);
    assertThat(RepoFileIndex.of(dir.toString(), null, 100, Duration.ofSeconds(-1))).isEmpty();
    assertThat(RepoFileIndex.of(dir.toString(), null, 100, Duration.ofSeconds(5))).hasSize(21);
  }
}
