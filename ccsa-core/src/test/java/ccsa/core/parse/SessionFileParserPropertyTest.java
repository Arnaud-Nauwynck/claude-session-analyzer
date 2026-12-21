package ccsa.core.parse;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.Entry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.AlphaChars;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.constraints.StringLength;

/**
 * Property tests for {@link SessionFileParser}: random truncation and random line order. Each
 * property computes the expected result from the generated line kinds, so no fixture is needed.
 */
class SessionFileParserPropertyTest {

  private static final String USER =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"s\",\"message\":{\"role\":\"user\",\"content\":\"hi\"}}";
  private static final String ASSISTANT =
      "{\"type\":\"assistant\",\"uuid\":\"a2\",\"parentUuid\":\"u1\",\"sessionId\":\"s\",\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"yo\"}]}}";
  private static final String SUMMARY =
      "{\"type\":\"summary\",\"summary\":\"done\",\"leafUuid\":\"a2\"}";

  /** Kinds 0..2 are entries, 3..5 are complete but rejected, 6 is blank and ignored. */
  private static final String[] LINES = {
    USER, ASSISTANT, SUMMARY, "not json", "[1,2]", "{\"type\":\"assist", "   "
  };

  private static final int MAX_ENTRY_KIND = 2;
  private static final int MAX_REJECTED_KIND = 5;

  private static boolean isEntry(int kind) {
    return kind <= MAX_ENTRY_KIND;
  }

  private static boolean isRejected(int kind) {
    return kind > MAX_ENTRY_KIND && kind <= MAX_REJECTED_KIND;
  }

  private static byte[] render(List<Integer> kinds) {
    StringBuilder sb = new StringBuilder();
    for (int k : kinds) {
      sb.append(LINES[k]).append('\n');
    }
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static ParseResult parseBytes(
      byte[] bytes, long startOffset, long startLineNo, List<Entry> out) throws IOException {
    Path f = Files.createTempFile("ccsa-prop-", ".jsonl");
    try {
      Files.write(f, bytes);
      return SessionFileParser.parse(f, startOffset, startLineNo, out::add);
    } finally {
      Files.deleteIfExists(f);
    }
  }

  /**
   * Cutting the file anywhere yields exactly the entries of its complete lines. The cut tail is not
   * consumed, and resuming from the returned offset recovers the rest of the file.
   */
  @Property(tries = 200)
  void truncationAtAnyByteKeepsCompleteLinesOnly(
      @ForAll @Size(min = 1, max = 25) List<@IntRange(min = 0, max = 6) Integer> kinds,
      @ForAll @IntRange(min = 0, max = Integer.MAX_VALUE) int cutSeed)
      throws IOException {
    byte[] full = render(kinds);
    int cut = Math.floorMod(cutSeed, full.length + 1);
    byte[] prefix = java.util.Arrays.copyOf(full, cut);

    List<Entry> got = new ArrayList<>();
    ParseResult r = parseBytes(prefix, 0, 1, got);

    int completeLines = 0;
    for (byte b : prefix) {
      if (b == '\n') {
        completeLines++;
      }
    }
    List<Long> expectedLineNos = new ArrayList<>();
    int expectedRejected = 0;
    for (int i = 0; i < completeLines; i++) {
      if (isEntry(kinds.get(i))) {
        expectedLineNos.add((long) i + 1);
      } else if (isRejected(kinds.get(i))) {
        expectedRejected++;
      }
    }

    assertThat(got).extracting(e -> e.pos().lineNo()).containsExactlyElementsOf(expectedLineNos);
    assertThat(r.entries()).isEqualTo(expectedLineNos.size());
    assertThat(r.skipped()).hasSize(expectedRejected);
    assertThat(r.nextLineNo()).isEqualTo(completeLines + 1L);
    assertThat(r.lastCompleteOffset()).isEqualTo(lastNewlineEnd(prefix));
    assertThat(r.warning()).isNull();

    // Resuming from the returned offset must read the cut-off tail and finish the file.
    List<Entry> rest = new ArrayList<>();
    ParseResult r2 = parseBytes(full, r.lastCompleteOffset(), r.nextLineNo(), rest);
    List<Entry> all = new ArrayList<>();
    ParseResult whole = parseBytes(full, 0, 1, all);
    assertThat(r.entries() + r2.entries()).isEqualTo(whole.entries());
    assertThat(rest.size() + got.size()).isEqualTo(all.size());
    assertThat(r2.lastCompleteOffset()).isEqualTo(full.length);
  }

  /** Any order of the same complete lines gives one entry per valid line, in file order. */
  @Property(tries = 200)
  void shuffledLinesGiveOneEntryPerValidLineInFileOrder(
      @ForAll @Size(min = 0, max = 30) List<@IntRange(min = 0, max = 6) Integer> kinds,
      @ForAll long seed)
      throws IOException {
    List<Integer> shuffled = new ArrayList<>(kinds);
    Collections.shuffle(shuffled, new Random(seed));
    byte[] bytes = render(shuffled);

    List<Entry> got = new ArrayList<>();
    ParseResult r = parseBytes(bytes, 0, 1, got);

    List<Long> expectedLineNos = new ArrayList<>();
    int expectedRejected = 0;
    for (int i = 0; i < shuffled.size(); i++) {
      if (isEntry(shuffled.get(i))) {
        expectedLineNos.add((long) i + 1);
      } else if (isRejected(shuffled.get(i))) {
        expectedRejected++;
      }
    }

    assertThat(got).extracting(e -> e.pos().lineNo()).containsExactlyElementsOf(expectedLineNos);
    assertThat(r.entries()).isEqualTo(expectedLineNos.size());
    assertThat(r.skipped()).hasSize(expectedRejected);
    assertThat(r.lastCompleteOffset()).isEqualTo(bytes.length);
    assertThat(r.nextLineNo()).isEqualTo(shuffled.size() + 1L);

    // Each entry's source span must hold the line it was parsed from.
    String text = new String(bytes, StandardCharsets.UTF_8);
    for (Entry e : got) {
      long off = e.pos().byteOffset();
      int len = e.pos().byteLength();
      String span = text.substring((int) off, (int) (off + len));
      assertThat(LINES).contains(span);
    }

    // Parsing the same bytes twice gives the same outcome.
    ParseResult again = parseBytes(bytes, 0, 1, new ArrayList<>());
    assertThat(again).isEqualTo(r);
  }

  /**
   * Garbage lines (non-JSON, but not blank) inserted anywhere are each counted as skipped, and the
   * entries keep their file order.
   */
  @Property(tries = 200)
  void garbageLinesAreCountedAsSkippedAndEntriesKeepTheirOrder(
      @ForAll @Size(min = 0, max = 20) List<@IntRange(min = 0, max = 2) Integer> kinds,
      @ForAll @Size(min = 0, max = 10)
          List<@StringLength(min = 1, max = 30) @AlphaChars String> junk,
      @ForAll long seed)
      throws IOException {
    List<String> lines = new ArrayList<>();
    for (int k : kinds) {
      lines.add(LINES[k]);
    }
    Random rnd = new Random(seed);
    for (String j : junk) {
      lines.add(rnd.nextInt(lines.size() + 1), "#" + j);
    }
    StringBuilder sb = new StringBuilder();
    for (String l : lines) {
      sb.append(l).append('\n');
    }
    byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);

    List<Entry> got = new ArrayList<>();
    ParseResult r = parseBytes(bytes, 0, 1, got);

    assertThat(got).hasSize(kinds.size());
    assertThat(r.skipped()).hasSize(junk.size());
    assertThat(got)
        .extracting(e -> e.header().type())
        .containsExactlyElementsOf(
            kinds.stream().map(SessionFileParserPropertyTest::typeOf).toList());
    List<Long> lineNos = got.stream().map(e -> e.pos().lineNo()).toList();
    assertThat(lineNos).isSorted();
  }

  private static String typeOf(int kind) {
    return switch (kind) {
      case 0 -> "user";
      case 1 -> "assistant";
      case 2 -> "summary";
      default -> throw new IllegalArgumentException("not an entry kind: " + kind);
    };
  }

  private static long lastNewlineEnd(byte[] prefix) {
    for (int i = prefix.length - 1; i >= 0; i--) {
      if (prefix[i] == '\n') {
        return i + 1L;
      }
    }
    return 0;
  }
}
