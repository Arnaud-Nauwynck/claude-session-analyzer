package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptExtractorTest {

  private static List<PromptRow> rows(String fixture) throws IOException {
    PromptExtractor extractor = new PromptExtractor();
    List<PromptRow> out = new ArrayList<>();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      extractor.extract(s, GoldenHarness.CTX).forEach(out::add);
    }
    return out;
  }

  /**
   * Hand-checked against the raw JSONL, counting user entries that are not only tool results.
   * real-30 has 3 such entries, one meta and two command entries.
   */
  @Test
  void realFixtureCountsMatchTheRawTranscript() throws IOException {
    List<PromptRow> rows = rows("real-30-376f96c0");
    assertThat(rows).hasSize(3);
    assertThat(rows.stream().filter(PromptRow::isMeta).count()).isEqualTo(1);
    assertThat(rows.stream().filter(PromptRow::isCommand).count()).isEqualTo(2);
  }

  /** Hand-checked: real-09 has 12 such entries, of which one is a system reminder. */
  @Test
  void subagentAndReminderCountsMatchTheRawTranscript() throws IOException {
    List<PromptRow> rows = rows("real-09-0c74e5b9");
    assertThat(rows).hasSize(12);
    assertThat(rows.stream().filter(PromptRow::isSystemReminder).count()).isEqualTo(1);
    assertThat(rows.stream().filter(PromptRow::isMeta).count()).isEqualTo(3);
  }

  /** Hand-checked: real-01 has one compaction summary, flagged and not a prompt. */
  @Test
  void compactionSummaryIsFlagged() throws IOException {
    List<PromptRow> rows = rows("real-01-4c4314bf");
    assertThat(rows).hasSize(6);
    assertThat(rows.stream().filter(PromptRow::isCompactSummary).count()).isEqualTo(1);
  }

  @Test
  void imagesAreAttachmentsAndToolResultsNeverAppear() throws IOException {
    List<PromptRow> rows = rows("syn-images-api-error");
    assertThat(rows).hasSize(2);
    assertThat(rows.stream().filter(PromptRow::hasAttachments).count()).isEqualTo(1);
    assertThat(rows).allSatisfy(r -> assertThat(r.entryUuid()).isNotNull());
  }

  @Test
  void lengthIsInCodePoints() throws IOException {
    List<PromptRow> rows = rows("syn-images-api-error");
    assertThat(rows)
        .allSatisfy(
            r ->
                assertThat(r.length())
                    .isEqualTo(r.text().codePointCount(0, r.text().length())));
  }
}
