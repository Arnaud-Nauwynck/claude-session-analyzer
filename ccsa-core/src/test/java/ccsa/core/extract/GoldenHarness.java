package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.RepoRootResolver;
import ccsa.core.schema.RowJson;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Runs extractors over corpus fixtures and compares the rows, one JSON line per row, with the
 * golden files in {@code ccsa-fixtures/src/test/resources/golden/<extractId>/<fixture>.jsonl}.
 */
final class GoldenHarness {

  /** Where the golden files are; the module directory is the working directory of the tests. */
  static final Path GOLDEN_DIR =
      Path.of(System.getProperty("golden.dir", "../ccsa-fixtures/src/test/resources/golden"))
          .toAbsolutePath()
          .normalize();

  /**
   * Fixed, machine-independent context: identity repo roots, a fixed clock, and an empty repo file
   * index, so that output does not depend on which files exist on the host running the test.
   */
  static final ExtractContext CTX =
      ExtractContext.of(
              "/home/ccsa-test",
              "/home/ccsa-test/.claude",
              (RepoRootResolver) cwd -> cwd,
              Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
          .withRepoFiles(root -> Set.of());

  private GoldenHarness() {}

  /** Whether {@code -Dgolden.update=true} asks to rewrite the golden files. */
  static boolean updating() {
    return Boolean.getBoolean("golden.update");
  }

  static Path goldenFile(String extractId, String fixture) {
    return GOLDEN_DIR.resolve(extractId).resolve(fixture + ".jsonl");
  }

  /**
   * The main sessions of a fixture, each assembled from its main file and its subagent files, as
   * the indexer and the CLI do. The files are passed in the given shuffled order when {@code
   * shuffle} is not null; the result must not depend on it.
   */
  static List<Session> sessions(String fixture, Random shuffle) throws IOException {
    List<Path> paths = jsonl(Corpus.path(fixture));
    List<Session> out = new ArrayList<>();
    for (Path main : paths) {
      if (isSubagentFile(main)) {
        continue;
      }
      String stem = main.getFileName().toString().replaceFirst("\\.jsonl$", "");
      Path subagents = main.resolveSibling(stem).resolve("subagents");
      List<SourceFile> files = new ArrayList<>();
      for (Path p : paths) {
        if (p.equals(main) || subagents.equals(p.getParent())) {
          files.add(SourceFile.read(p));
        }
      }
      if (shuffle != null) {
        Collections.shuffle(files, shuffle);
      }
      out.add(SessionAssembler.assemble(stem, files));
    }
    return out;
  }

  /** The rows of all sessions, one JSON line per row, each line ending with a newline. */
  static String render(Extractor<?> extractor, List<Session> sessions) {
    StringBuilder sb = new StringBuilder();
    for (Session s : sessions) {
      rows(extractor, s).forEach(line -> sb.append(line).append('\n'));
    }
    return sb.toString();
  }

  private static <R extends Record> Stream<String> rows(Extractor<R> extractor, Session s) {
    return extractor.extract(s, CTX).map(RowJson::toJson);
  }

  /**
   * Compares rendered output with the golden file, or writes it under update mode.
   *
   * @return empty when they match (or were written), otherwise the failure message
   */
  static Optional<String> compare(String actual, Path expectedFile) {
    try {
      if (updating()) {
        Files.createDirectories(expectedFile.getParent());
        Files.writeString(expectedFile, actual);
        return Optional.empty();
      }
      if (!Files.exists(expectedFile)) {
        return Optional.of(
            "missing golden " + expectedFile + "; run with -Dgolden.update=true to create it");
      }
      String expected = Files.readString(expectedFile);
      if (expected.equals(actual)) {
        return Optional.empty();
      }
      return Optional.of("golden mismatch for " + expectedFile + "\n" + diff(expected, actual));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** First differing line, for a readable failure message. */
  private static String diff(String expected, String actual) {
    String[] e = expected.split("\n", -1);
    String[] a = actual.split("\n", -1);
    for (int i = 0; i < Math.max(e.length, a.length); i++) {
      String el = i < e.length ? e[i] : "<end>";
      String al = i < a.length ? a[i] : "<end>";
      if (!el.equals(al)) {
        return "first difference at line "
            + (i + 1)
            + "\n  expected: "
            + el
            + "\n  actual:   "
            + al;
      }
    }
    return "identical lines, different final newline";
  }

  /** Asserts that rendering is stable: same order, and same output with shuffled inputs. */
  static void assertDeterministic(Extractor<?> extractor, String fixture, String first)
      throws IOException {
    assertThat(render(extractor, sessions(fixture, null))).isEqualTo(first);
    assertThat(render(extractor, sessions(fixture, new Random(42)))).isEqualTo(first);
  }

  static List<Path> jsonl(Path root) throws IOException {
    try (Stream<Path> s = Files.walk(root)) {
      return s.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList();
    }
  }

  private static boolean isSubagentFile(Path p) {
    Path dir = p.getParent();
    return dir != null
        && dir.getFileName() != null
        && dir.getFileName().toString().equals("subagents");
  }
}
