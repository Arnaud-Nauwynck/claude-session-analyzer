package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.pattern.PatternFile;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.fixtures.Corpus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * The built-in pattern pack over every corpus fixture: for each fixture, the number of tool calls
 * each pattern classifies, one JSON line per pattern sorted by name. Golden files live in {@code
 * golden/PACK/<fixture>.jsonl}; {@code -Dgolden.update=true} rewrites them.
 */
class PatternPackGoldenTest {

  private static final String ID = "PACK";
  private static final ObjectMapper JSON = new ObjectMapper();

  @TestFactory
  Stream<DynamicTest> classificationMatchesGolden() {
    return Corpus.fixtures().stream()
        .map(f -> DynamicTest.dynamicTest(ID + " / " + f, () -> check(f)));
  }

  private static void check(String fixture) throws IOException {
    PatternSet set = PatternLibrary.compile(PatternFile.empty());
    String first = render(set, GoldenHarness.sessions(fixture, null));
    assertThat(render(set, GoldenHarness.sessions(fixture, new Random(42)))).isEqualTo(first);

    Optional<String> failure =
        GoldenHarness.compare(first, GoldenHarness.goldenFile(ID, fixture));
    assertThat(failure).as("golden check").isEmpty();
  }

  /** The count of calls per pattern over all sessions, one JSON line per pattern. */
  static String render(PatternSet set, List<Session> sessions) {
    Map<String, Integer> counts = new TreeMap<>();
    Map<String, String> groups = new TreeMap<>();
    for (Session s : sessions) {
      for (ToolCall c : ToolCalls.pair(s)) {
        for (PatternId id : set.match(c)) {
          counts.merge(id.name(), 1, Integer::sum);
          groups.putIfAbsent(id.name(), id.group());
        }
      }
    }
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, Integer> e : counts.entrySet()) {
      ObjectNode line = JSON.createObjectNode();
      line.put("pattern", e.getKey());
      line.put("group", groups.get(e.getKey()));
      line.put("count", e.getValue());
      sb.append(line).append('\n');
    }
    return sb.toString();
  }
}
