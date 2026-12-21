package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * For each registered extractor and each corpus fixture: the output matches the golden file, and is
 * identical on a second run and with the input files shuffled. Run with {@code
 * -Dgolden.update=true} to rewrite the golden files.
 */
class GoldenTest {

  @TestFactory
  Stream<DynamicTest> goldenFilesMatch() {
    List<Extractor<?>> extractors = ExtractorRegistry.load().all();
    return extractors.stream()
        .flatMap(
            e ->
                Corpus.fixtures().stream()
                    .map(f -> DynamicTest.dynamicTest(e.id() + " / " + f, () -> check(e, f))));
  }

  private static void check(Extractor<?> extractor, String fixture) throws IOException {
    String actual = GoldenHarness.render(extractor, GoldenHarness.sessions(fixture, null));
    GoldenHarness.assertDeterministic(extractor, fixture, actual);

    Optional<String> failure =
        GoldenHarness.compare(actual, GoldenHarness.goldenFile(extractor.id(), fixture));
    assertThat(failure).as("golden check").isEmpty();
  }
}
