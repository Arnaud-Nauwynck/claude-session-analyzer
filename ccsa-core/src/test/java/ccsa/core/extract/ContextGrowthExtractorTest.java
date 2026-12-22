package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.fixtures.Corpus;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class ContextGrowthExtractorTest {

  private final ContextGrowthExtractor growth = new ContextGrowthExtractor();
  private final AssistantTurnExtractor turns = new AssistantTurnExtractor();

  /** One E13 row per E02 row, with the same agent, turn and context tokens. */
  @TestFactory
  List<DynamicTest> rowsMatchAssistantTurns() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    f,
                    () -> {
                      for (Session s : GoldenHarness.sessions(f, null)) {
                        List<AssistantTurnRow> expected =
                            turns.extract(s, GoldenHarness.CTX).toList();
                        List<ContextGrowthRow> actual =
                            growth.extract(s, GoldenHarness.CTX).toList();
                        assertThat(actual).hasSameSizeAs(expected);
                        for (int i = 0; i < expected.size(); i++) {
                          assertThat(actual.get(i).agentId()).isEqualTo(expected.get(i).agentId());
                          assertThat(actual.get(i).turn()).isEqualTo(expected.get(i).index());
                          assertThat(actual.get(i).contextTokens())
                              .isEqualTo(expected.get(i).contextTokens());
                          assertThat(actual.get(i).messageId())
                              .isEqualTo(expected.get(i).messageId());
                          assertThat(actual.get(i).entryUuid())
                              .isEqualTo(expected.get(i).entryUuid());
                          assertThat(actual.get(i).sessionId()).isEqualTo(s.id());
                        }
                      }
                    }))
        .toList();
  }

  /** The first turn of each agent has no delta; every other delta is against the previous turn. */
  @TestFactory
  List<DynamicTest> deltaIsAgainstPreviousTurnOfSameAgent() {
    return Corpus.fixtures().stream()
        .map(
            f ->
                DynamicTest.dynamicTest(
                    f,
                    () -> {
                      for (Session s : GoldenHarness.sessions(f, null)) {
                        Map<String, Long> previous = new HashMap<>();
                        for (ContextGrowthRow r : growth.extract(s, GoldenHarness.CTX).toList()) {
                          String agent = Objects.toString(r.agentId(), "");
                          Long prev = previous.put(agent, r.contextTokens());
                          if (prev == null) {
                            assertThat(r.delta()).isNull();
                            assertThat(r.turn()).isZero();
                          } else {
                            assertThat(r.delta()).isEqualTo(r.contextTokens() - prev);
                          }
                        }
                      }
                    }))
        .toList();
  }

  /** Compactions are flagged, and the context drop after a compaction is visible as a delta. */
  @Test
  void compactionBoundariesAreFlaggedInTheCorpus() throws java.io.IOException {
    long flagged = 0;
    long negativeAfterFlag = 0;
    for (String f : Corpus.fixtures()) {
      for (Session s : GoldenHarness.sessions(f, null)) {
        for (ContextGrowthRow r : growth.extract(s, GoldenHarness.CTX).toList()) {
          if (r.compactionBefore()) {
            flagged++;
            if (r.delta() != null && r.delta() < 0) {
              negativeAfterFlag++;
            }
          }
        }
      }
    }
    assertThat(flagged).as("compaction-flagged turns in corpus").isPositive();
    assertThat(negativeAfterFlag).as("flagged turns whose context dropped").isPositive();
  }
}
