package ccsa.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Checks that the corpus manifest matches the directories and covers every required feature. */
class ManifestTest {

  /** Every feature the corpus must exercise in at least one fixture (PRD Testing strategy). */
  static final List<String> REQUIRED_FEATURES =
      List.of(
          "resumed",
          "forked",
          "subagents",
          "compaction",
          "interrupt",
          "truncated_last_line",
          "image",
          "mcp",
          "bash_side_effects",
          "edit_tools",
          "read_tools",
          "todo_tools",
          "exit_plan_mode",
          "api_error",
          "thinking");

  @Test
  void everyRequiredFeatureIsCoveredByAFixture() {
    Set<String> covered = new TreeSet<>();
    for (String fixture : Corpus.fixtures()) {
      covered.addAll(Corpus.features(fixture));
    }
    assertThat(covered).containsAll(REQUIRED_FEATURES);
  }

  @Test
  void manifestListsEveryFixtureDirectoryAndNothingMore() throws IOException {
    Set<String> onDisk = new TreeSet<>();
    try (Stream<Path> dirs = Files.list(Corpus.rootPath())) {
      dirs.filter(Files::isDirectory).map(p -> p.getFileName().toString()).forEach(onDisk::add);
    }
    assertThat(Corpus.fixtures()).containsExactlyInAnyOrderElementsOf(onDisk);
  }

  @Test
  void corpusHasAtLeastThirtyRealSessions() {
    long real =
        Corpus.fixtures().stream()
            .filter(f -> f.startsWith("real-"))
            .filter(f -> !f.equals("real-secondary"))
            .count();
    assertThat(real).isGreaterThanOrEqualTo(30);
  }
}
