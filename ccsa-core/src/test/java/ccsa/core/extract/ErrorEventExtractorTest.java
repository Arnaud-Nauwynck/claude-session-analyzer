package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ErrorEventExtractorTest {

  private static List<ErrorEventRow> rows(String fixture) throws IOException {
    ErrorEventExtractor extractor = new ErrorEventExtractor();
    List<ErrorEventRow> out = new ArrayList<>();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      extractor.extract(s, GoldenHarness.CTX).forEach(out::add);
    }
    return out;
  }

  private static Map<ErrorEventRow.Kind, Long> kinds(String fixture) throws IOException {
    return rows(fixture).stream()
        .collect(Collectors.groupingBy(ErrorEventRow::kind, Collectors.counting()));
  }

  /** Hand-checked against the raw JSONL: real-02 has two error results in transcript entries. */
  @Test
  void realFixtureCountsMatchTheRawTranscript() throws IOException {
    assertThat(kinds("real-02-ff260299")).isEqualTo(Map.of(ErrorEventRow.Kind.TOOL_ERROR, 2L));
  }

  /** Hand-checked: real-03 has one error result and one user interruption text. */
  @Test
  void interruptionAndErrorInRealFixture() throws IOException {
    assertThat(kinds("real-03-097a7ee0"))
        .isEqualTo(
            Map.of(ErrorEventRow.Kind.TOOL_ERROR, 1L, ErrorEventRow.Kind.USER_INTERRUPT, 1L));
  }

  /** The synthetic fixture exercises every kind; each has one event except the API errors. */
  @Test
  void everyKindAppearsInTheSyntheticFixture() throws IOException {
    List<ErrorEventRow> rows = rows("syn-error-kinds");
    assertThat(kinds("syn-error-kinds"))
        .isEqualTo(
            Map.of(
                ErrorEventRow.Kind.TOOL_ERROR, 1L,
                ErrorEventRow.Kind.TOOL_REJECTED, 1L,
                ErrorEventRow.Kind.USER_INTERRUPT, 1L,
                ErrorEventRow.Kind.ORPHAN_TOOL_USE, 1L,
                ErrorEventRow.Kind.API_ERROR, 2L));
    assertThat(rows)
        .anySatisfy(
            r -> {
              assertThat(r.kind()).isEqualTo(ErrorEventRow.Kind.ORPHAN_TOOL_USE);
              assertThat(r.toolUseId()).isEqualTo("toolu_e3");
              assertThat(r.tool()).isEqualTo("Read");
            });
    assertThat(rows)
        .anySatisfy(
            r -> {
              assertThat(r.kind()).isEqualTo(ErrorEventRow.Kind.TOOL_REJECTED);
              assertThat(r.tool()).isEqualTo("Bash");
            });
  }

  @Test
  void headIsSingleLinedAndCut() {
    assertThat(ErrorEventExtractor.head("line one\nline two\r\n  ")).isEqualTo("line one line two");
    assertThat(ErrorEventExtractor.head("   ")).isNull();
    assertThat(ErrorEventExtractor.head("x".repeat(600))).hasSize(512);
  }

  @Test
  void systemSubtypeNamingAnErrorIsAnApiError() {
    assertThat(ErrorEventExtractor.namesAnError("api_error")).isTrue();
    assertThat(ErrorEventExtractor.namesAnError("turn_duration")).isFalse();
    assertThat(ErrorEventExtractor.namesAnError(null)).isFalse();
  }
}
