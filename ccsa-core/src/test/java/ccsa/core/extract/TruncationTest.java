package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.text.Texts;
import org.junit.jupiter.api.Test;

class TruncationTest {

  private static final String EMOJI = "\uD83D\uDE00";

  @Test
  void countsCodePointsNotUtf16Units() {
    String short200 = EMOJI.repeat(200); // 400 units, 200 code points
    assertThat(Texts.head(short200, 300)).isEqualTo(short200);
    assertThat(SubagentTreeExtractor.head(short200)).isEqualTo(short200);
    assertThat(SessionSummaryExtractor.truncate(short200))
        .isEqualTo(Texts.head(short200, SessionSummaryExtractor.TITLE_MAX));
    assertThat(Texts.head(EMOJI.repeat(400), 300)).isEqualTo(EMOJI.repeat(300));
    assertThat(Texts.head("ab" + EMOJI, 3)).isEqualTo("ab" + EMOJI);
    assertThat(Texts.head("abcd", 3)).isEqualTo("abc");
    assertThat(Texts.head(null, 3)).isNull();
  }
}
