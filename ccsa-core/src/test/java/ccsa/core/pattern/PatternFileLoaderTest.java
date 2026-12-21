package ccsa.core.pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PatternFileLoaderTest {

  @TempDir Path tmp;

  private Path write(Path file, String content) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
    return file;
  }

  @Test
  void discoverFindsNearestFileAboveStart() throws IOException {
    Path outer = write(tmp.resolve(".ccsa/patterns.yaml"), "version: 1\n");
    Path inner = write(tmp.resolve("a/b/.ccsa/patterns.yaml"), "version: 1\n");
    Path start = tmp.resolve("a/b/c");
    Files.createDirectories(start);

    assertThat(PatternFileLoader.discover(start)).contains(inner);
    assertThat(PatternFileLoader.discover(tmp.resolve("a"))).contains(outer);
  }

  @Test
  void discoverIgnoresDirectoryNamedLikeFile() throws IOException {
    Files.createDirectories(tmp.resolve(".ccsa/patterns.yaml"));

    assertThat(PatternFileLoader.discover(tmp))
        .isNotEqualTo(Optional.of(tmp.resolve(PatternFileLoader.RELATIVE_PATH)));
  }

  @Test
  void readReturnsTheFilePatterns() throws IOException {
    Path f =
        write(
            tmp.resolve("p.yaml"),
            "version: 1\nmatchMode: ALL\nbuiltinPack: false\npatterns:\n"
                + "  - name: only-ls\n    syntax: RULE\n    expression: Bash(ls*)\n");

    PatternFile file = PatternFileLoader.read(f);

    assertThat(file.matchMode()).isEqualTo(MatchMode.ALL);
    assertThat(file.builtinPack()).isFalse();
    assertThat(file.patterns()).extracting(PatternDef::name).containsExactly("only-ls");
  }

  @Test
  void readReportsEveryProblem() throws IOException {
    Path f = write(tmp.resolve("bad.yaml"), "version: 2\nbogus: 1\n");

    PatternFileException e =
        catchThrowableOfType(
            () -> PatternFileLoader.read(f), PatternFileException.class);
    assertThat(e).isNotNull();
    assertThat(e.errors()).anyMatch(s -> s.contains("version"));
    assertThat(e.errors()).anyMatch(s -> s.contains("bogus"));
  }

  @Test
  void readOfMissingFileIsIoError() {
    assertThatThrownBy(() -> PatternFileLoader.read(tmp.resolve("missing.yaml")))
        .isInstanceOf(IOException.class);
  }
}
