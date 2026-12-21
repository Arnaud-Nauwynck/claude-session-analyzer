package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

class AssistantTurnExtractorTest {

  private final AssistantTurnExtractor turns = new AssistantTurnExtractor();
  private final SessionSummaryExtractor summary = new SessionSummaryExtractor();

  /** The token totals of the E02 rows of each session equal the E01 totals of that session. */
  @TestFactory
  List<DynamicTest> turnTotalsEqualSessionTotals() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    f,
                    () -> {
                      for (Session s : GoldenHarness.sessions(f, null)) {
                        List<AssistantTurnRow> rows =
                            turns.extract(s, GoldenHarness.CTX).toList();
                        SessionSummaryRow total =
                            summary.extract(s, GoldenHarness.CTX).findFirst().orElseThrow();

                        assertThat(rows.stream().mapToLong(AssistantTurnRow::inputTokens).sum())
                            .as("input of %s", s.id())
                            .isEqualTo(total.inputTokens());
                        assertThat(rows.stream().mapToLong(AssistantTurnRow::outputTokens).sum())
                            .as("output of %s", s.id())
                            .isEqualTo(total.outputTokens());
                        assertThat(
                                rows.stream().mapToLong(AssistantTurnRow::cacheReadTokens).sum())
                            .as("cacheRead of %s", s.id())
                            .isEqualTo(total.cacheReadTokens());
                        assertThat(
                                rows.stream().mapToLong(AssistantTurnRow::cacheCreationTokens).sum())
                            .as("cacheCreation of %s", s.id())
                            .isEqualTo(total.cacheCreationTokens());
                      }
                    }))
        .toList();
  }

  @TestFactory
  List<DynamicTest> contextTokensAreTheSumOfInputAndCache() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    f,
                    () -> {
                      for (Session s : GoldenHarness.sessions(f, null)) {
                        for (AssistantTurnRow r :
                            turns.extract(s, GoldenHarness.CTX).toList()) {
                          assertThat(r.contextTokens())
                              .isEqualTo(
                                  r.inputTokens() + r.cacheReadTokens() + r.cacheCreationTokens());
                          assertThat(r.messageId()).isNotNull();
                          assertThat(r.entryUuid()).isNotNull();
                        }
                      }
                    }))
        .toList();
  }
}
