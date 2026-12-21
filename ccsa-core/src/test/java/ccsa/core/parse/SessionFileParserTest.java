package ccsa.core.parse;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.Entry;
import ccsa.core.model.UserEntry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionFileParserTest {

  @TempDir Path dir;

  private static final String USER1 =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"s\",\"message\":{\"role\":\"user\",\"content\":\"hi\"}}";
  private static final String ASSISTANT2 =
      "{\"type\":\"assistant\",\"uuid\":\"a2\",\"parentUuid\":\"u1\",\"sessionId\":\"s\",\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"yo\"}]}}";
  private static final String SUMMARY3 =
      "{\"type\":\"summary\",\"summary\":\"done\",\"leafUuid\":\"a2\"}";

  private Path write(String name, String content) throws IOException {
    Path f = dir.resolve(name);
    Files.write(f, content.getBytes(StandardCharsets.UTF_8));
    return f;
  }

  private static List<Entry> collect(
      Path f, long startOffset, long startLine, List<ParseResult> out) throws IOException {
    List<Entry> got = new ArrayList<>();
    out.add(SessionFileParser.parse(f, startOffset, startLine, got::add));
    return got;
  }

  @Test
  void normalFileGivesEntriesWithSourcePositions() throws IOException {
    String content = USER1 + "\n" + ASSISTANT2 + "\n" + SUMMARY3 + "\n";
    Path f = write("normal.jsonl", content);
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(got).hasSize(3);
    assertThat(r.entries()).isEqualTo(3);
    assertThat(r.lastCompleteOffset()).isEqualTo(content.getBytes(StandardCharsets.UTF_8).length);
    assertThat(r.nextLineNo()).isEqualTo(4);
    assertThat(r.skipped()).isEmpty();
    assertThat(r.warning()).isNull();
    assertThat(got.get(0)).isInstanceOf(UserEntry.class);
    assertThat(got.get(0).pos().lineNo()).isEqualTo(1);
    assertThat(got.get(0).pos().byteOffset()).isEqualTo(0);
    assertThat(got.get(0).pos().byteLength()).isEqualTo(USER1.length());
    assertThat(got.get(1).pos().lineNo()).isEqualTo(2);
    assertThat(got.get(1).pos().byteOffset()).isEqualTo(USER1.length() + 1);
  }

  @Test
  void emptyFileGivesNothing() throws IOException {
    Path f = write("empty.jsonl", "");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);
    assertThat(got).isEmpty();
    assertThat(r.entries()).isZero();
    assertThat(r.lastCompleteOffset()).isZero();
    assertThat(r.skipped()).isEmpty();
  }

  @Test
  void truncatedLastLineIsNotConsumed() throws IOException {
    String complete = USER1 + "\n";
    Path f = write("truncated.jsonl", complete + "{\"type\":\"assist");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(got).hasSize(1);
    assertThat(r.skipped()).isEmpty();
    assertThat(r.lastCompleteOffset()).isEqualTo(complete.length());
    assertThat(r.nextLineNo()).isEqualTo(2);
  }

  @Test
  void malformedMiddleLineIsCountedAndSkipped() throws IOException {
    Path f = write("malformed.jsonl", USER1 + "\n{not json\n" + SUMMARY3 + "\n");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(got).hasSize(2);
    assertThat(r.entries()).isEqualTo(2);
    assertThat(r.skipped()).hasSize(1);
    assertThat(r.skipped().get(0).lineNo()).isEqualTo(2);
    assertThat(r.skipped().get(0).offset()).isEqualTo(USER1.length() + 1);
    assertThat(r.skipped().get(0).reason()).startsWith("malformed JSON");
    assertThat(r.lastCompleteOffset()).isEqualTo(Files.size(f));
  }

  @Test
  void nonObjectJsonLineIsSkipped() throws IOException {
    Path f = write("array.jsonl", "[1,2,3]\n\"str\"\n" + SUMMARY3 + "\n");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(got).hasSize(1);
    assertThat(r.skipped()).hasSize(2);
    assertThat(r.skipped().get(0).reason()).isEqualTo("not a JSON object");
  }

  @Test
  void trailingGarbageAfterValueIsRejected() throws IOException {
    Path f = write("garbage.jsonl", USER1 + " xyz\n");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);
    assertThat(got).isEmpty();
    assertThat(r.skipped()).hasSize(1);
  }

  @Test
  void crlfLinesAreTolerated() throws IOException {
    Path f = write("crlf.jsonl", USER1 + "\r\n" + SUMMARY3 + "\r\n");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(got).hasSize(2);
    assertThat(got.get(0).pos().byteLength()).isEqualTo(USER1.length());
    assertThat(got.get(1).pos().byteOffset()).isEqualTo(USER1.length() + 2);
    assertThat(r.lastCompleteOffset()).isEqualTo(Files.size(f));
  }

  @Test
  void blankLinesAreIgnoredButStillCounted() throws IOException {
    Path f = write("blank.jsonl", USER1 + "\n\n   \n" + SUMMARY3 + "\n");
    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);
    assertThat(got).hasSize(2);
    assertThat(r.skipped()).isEmpty();
    assertThat(got.get(1).pos().lineNo()).isEqualTo(4);
  }

  @Test
  void startingMidFileGivesExactlyTheRemainingEntries() throws IOException {
    Path f = write("resume.jsonl", USER1 + "\n" + ASSISTANT2 + "\n" + SUMMARY3 + "\n");
    List<Entry> all = new ArrayList<>();
    ParseResult full = SessionFileParser.parse(f, all::add);

    // Resume from the second entry's offset, as an incremental run would.
    long secondOffset = all.get(1).pos().byteOffset();
    List<ParseResult> results = new ArrayList<>();
    List<Entry> rest = collect(f, secondOffset, 2, results);

    assertThat(rest).hasSize(2);
    assertThat(rest.get(0).uuid()).isEqualTo("a2");
    assertThat(rest.get(1).pos()).isEqualTo(all.get(2).pos());
    assertThat(results.get(0).warning()).isNull();
    assertThat(results.get(0).lastCompleteOffset()).isEqualTo(full.lastCompleteOffset());
  }

  @Test
  void startOffsetNotAfterNewlineFallsBackToFullParseWithWarning() throws IOException {
    Path f = write("badstart.jsonl", USER1 + "\n" + SUMMARY3 + "\n");
    List<ParseResult> results = new ArrayList<>();
    List<Entry> got = collect(f, 3, 2, results);

    assertThat(got).hasSize(2);
    assertThat(results.get(0).warning()).isNotNull().contains("re-parsed from offset 0");
  }

  @Test
  void startOffsetPastEndFallsBackWithWarning() throws IOException {
    Path f = write("pastend.jsonl", USER1 + "\n");
    List<ParseResult> results = new ArrayList<>();
    List<Entry> got = collect(f, 10_000, 5, results);

    assertThat(got).hasSize(1);
    assertThat(results.get(0).warning()).isNotNull();
  }

  @Test
  void lineLargerThanBufferAndAcrossChunkBoundariesIsParsed() throws IOException {
    String big = "x".repeat(200_000);
    String bigUser =
        "{\"type\":\"user\",\"uuid\":\"big\",\"message\":{\"role\":\"user\",\"content\":\""
            + big
            + "\"}}";
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 2_000; i++) {
      sb.append(USER1).append('\n');
    }
    sb.append(bigUser).append('\n').append(SUMMARY3).append('\n');
    Path f = write("chunks.jsonl", sb.toString());

    List<Entry> got = new ArrayList<>();
    ParseResult r = SessionFileParser.parse(f, got::add);

    assertThat(r.entries()).isEqualTo(2_002);
    assertThat(r.skipped()).isEmpty();
    assertThat(got.get(2_000).uuid()).isEqualTo("big");
    assertThat(got.get(2_000).pos().byteLength()).isEqualTo(bigUser.length());
    assertThat(got.get(2_001).pos().lineNo()).isEqualTo(2_002);
    assertThat(r.lastCompleteOffset()).isEqualTo(Files.size(f));
  }

  @Test
  void parsingIsDeterministic() throws IOException {
    Path f = write("det.jsonl", USER1 + "\n" + ASSISTANT2 + "\n" + SUMMARY3 + "\n");
    List<Entry> a = new ArrayList<>();
    List<Entry> b = new ArrayList<>();
    SessionFileParser.parse(f, a::add);
    SessionFileParser.parse(f, b::add);
    assertThat(a).isEqualTo(b);
  }
}
