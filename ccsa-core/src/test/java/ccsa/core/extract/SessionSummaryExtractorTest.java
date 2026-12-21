package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class SessionSummaryExtractorTest {

  private static final String RESUMED = "11111111-0000-4000-8000-000000000002";
  private static final String RESUMED_PARENT = "11111111-0000-4000-8000-000000000001";

  private final SessionSummaryExtractor extractor = new SessionSummaryExtractor();

  @Test
  void resumedSessionShowsItsParent() throws IOException {
    List<Session> sessions = GoldenHarness.sessions("syn-resumed", null);
    Session resumed =
        sessions.stream().filter(s -> s.id().equals(RESUMED)).findFirst().orElseThrow();

    SessionSummaryRow row = extractor.extract(resumed, GoldenHarness.CTX).findFirst().orElseThrow();

    assertThat(row.isResumed()).isTrue();
    assertThat(row.parentSessionId()).isEqualTo(RESUMED_PARENT);
    assertThat(row.sessionId()).isEqualTo(RESUMED);
    assertThat(row.entryUuid()).isNotNull();
  }

  @Test
  void titleIsTheFirstLineOfTheFirstPromptTruncatedTo120() {
    assertThat(SessionSummaryExtractor.firstLine("  hello there \nsecond line"))
        .isEqualTo("hello there");
    assertThat(SessionSummaryExtractor.firstLine("   ")).isEmpty();

    String long200 = "x".repeat(200);
    assertThat(SessionSummaryExtractor.truncate(long200)).hasSize(120);
    String short5 = "abcde";
    assertThat(SessionSummaryExtractor.truncate(short5)).isEqualTo(short5);
    // code points, not chars: 120 emoji must be kept whole
    String emoji = "\uD83D\uDE00".repeat(130);
    String kept = SessionSummaryExtractor.truncate(emoji);
    assertThat(kept.codePointCount(0, kept.length())).isEqualTo(120);
    assertThat(kept).isEqualTo("\uD83D\uDE00".repeat(120));
  }

  @TestFactory
  List<DynamicTest> titlesAndCountsFollowTheRules() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    f,
                    () -> {
                      for (Session s : GoldenHarness.sessions(f, null)) {
                        SessionSummaryRow row =
                            extractor.extract(s, GoldenHarness.CTX).findFirst().orElseThrow();
                        assertThat(row.sessionId()).isEqualTo(s.id());
                        assertThat(row.inputTokens()).isNotNegative();
                        if (row.title() != null) {
                          assertThat(row.title()).doesNotContain("\n");
                          assertThat(row.title().codePointCount(0, row.title().length()))
                              .isLessThanOrEqualTo(SessionSummaryExtractor.TITLE_MAX);
                        }
                      }
                    }))
        .toList();
  }
}
