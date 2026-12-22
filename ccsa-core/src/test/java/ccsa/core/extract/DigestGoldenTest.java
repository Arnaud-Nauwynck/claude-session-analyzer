package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.digest.DigestRenderer;
import ccsa.core.session.Session;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The fact digest (E14) of each main session of each corpus fixture: the Markdown and JSON forms
 * match their golden files under {@code golden/E14/}, are identical on a second run and with the
 * input files shuffled, and the size relative to the raw session is reported. Run with {@code
 * -Dgolden.update=true} to rewrite the golden files.
 */
class DigestGoldenTest {

  private static final String ID = "E14";

  @TestFactory
  Stream<DynamicTest> digestGoldenFilesMatch() {
    return Corpus.fixtures().stream()
        .flatMap(
            f ->
                Stream.of(
                    DynamicTest.dynamicTest(ID + " md / " + f, () -> check(f, "md")),
                    DynamicTest.dynamicTest(ID + " json / " + f, () -> check(f, "json"))));
  }

  private static void check(String fixture, String ext) throws IOException {
    DigestRenderer.Format format =
        ext.equals("md") ? DigestRenderer.Format.MD : DigestRenderer.Format.JSON;
    String actual = render(fixture, null, format);
    assertThat(render(fixture, new Random(42), format)).isEqualTo(actual);
    assertThat(render(fixture, null, format)).isEqualTo(actual);

    Path golden = GoldenHarness.GOLDEN_DIR.resolve(ID).resolve(fixture + "." + ext);
    Optional<String> failure = GoldenHarness.compare(actual, golden);
    assertThat(failure).as("golden check").isEmpty();
  }

  /** Renders the digest of every main session of the fixture, separated by a blank line. */
  private static String render(String fixture, Random shuffle, DigestRenderer.Format format)
      throws IOException {
    List<Session> sessions = GoldenHarness.sessions(fixture, shuffle);
    // The todos/ files of the fixture feed the E09 cross-check, as the CLI and server supply them.
    Path configDir = Corpus.materialize(fixture).resolve("claude");
    ExtractContext ctx = GoldenHarness.CTX.withTodoFiles(TodoFileReader.read(configDir));
    StringBuilder sb = new StringBuilder();
    for (Session s : sessions) {
      sb.append(DigestRenderer.render(s, ctx, format));
      sb.append(format == DigestRenderer.Format.MD ? "\n" : "\n\n");
    }
    return sb.toString();
  }

  /** Reports, for information, the digest size against the raw session bytes. */
  @TestFactory
  Stream<DynamicTest> digestSizeReport() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    ID + " size / " + f,
                    () -> {
                      long raw = rawBytes(f);
                      String md = render(f, null, DigestRenderer.Format.MD);
                      long bytes = md.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                      System.out.printf(
                          "E14 size %s: digest %d bytes, raw %d bytes, ratio %.4f%n",
                          f, bytes, raw, raw == 0 ? 0.0 : (double) bytes / raw);
                    }));
  }

  private static long rawBytes(String fixture) throws IOException {
    try (Stream<Path> files = Files.walk(Corpus.path(fixture))) {
      return files
          .filter(p -> p.toString().endsWith(".jsonl"))
          .mapToLong(
              p -> {
                try {
                  return Files.size(p);
                } catch (IOException e) {
                  throw new java.io.UncheckedIOException(e);
                }
              })
          .sum();
    }
  }
}
