package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompactionExtractorTest {

  private final CompactionExtractor compaction = new CompactionExtractor();

  /** real-01 has one auto compaction, followed by a summary and a next assistant turn. */
  @Test
  void compactionOfRealFixtureHasTriggerTokensAndSummary() throws java.io.IOException {
    List<CompactionRow> rows = rowsOf("real-01-4c4314bf");

    assertThat(rows).hasSize(1);
    CompactionRow r = rows.get(0);
    assertThat(r.entryUuid()).isEqualTo("d3f83505-f8d1-4a1f-abe8-32515beac90c");
    assertThat(r.sessionId()).isEqualTo("4c4314bf-4d10-47d6-a694-1d087eaf3a5a");
    assertThat(r.agentId()).isNull();
    assertThat(r.ts()).isNotNull();
    assertThat(r.compactTrigger()).isEqualTo("auto");
    assertThat(r.preTokens()).isEqualTo(205247L);
    assertThat(r.postTokens()).isNotNull().isPositive();
    assertThat(r.summaryText()).startsWith("This session is being continued");
  }

  /** Every compact_boundary entry of every fixture gives exactly one row, in entry order. */
  @Test
  void oneRowPerBoundaryEntry() throws java.io.IOException {
    for (String f : ccsa.fixtures.Corpus.fixtures()) {
      for (Session s : GoldenHarness.sessions(f, null)) {
        long boundaries =
            s.entries().stream()
                .filter(
                    se ->
                        se.entry() instanceof ccsa.core.model.SystemEntry sys
                            && CompactionExtractor.COMPACT_BOUNDARY.equals(sys.subtype()))
                .count();
        List<CompactionRow> rows = compaction.extract(s, GoldenHarness.CTX).toList();
        assertThat(rows).as(f).hasSize((int) boundaries);
        rows.forEach(r -> assertThat(r.sessionId()).isEqualTo(s.id()));
      }
    }
  }

  private List<CompactionRow> rowsOf(String fixture) throws java.io.IOException {
    List<CompactionRow> all = new java.util.ArrayList<>();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      all.addAll(compaction.extract(s, GoldenHarness.CTX).toList());
    }
    return all;
  }
}
