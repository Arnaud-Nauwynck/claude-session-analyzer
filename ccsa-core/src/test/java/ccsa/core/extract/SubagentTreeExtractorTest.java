package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.TokenUsage;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class SubagentTreeExtractorTest {

  private static List<SubagentRow> rows(Session s) {
    return new SubagentTreeExtractor().extract(s, GoldenHarness.CTX).toList();
  }

  @TestFactory
  java.util.stream.Stream<DynamicTest> treeIsConsistentOnEveryFixture() {
    return Corpus.fixtures().stream().map(f -> DynamicTest.dynamicTest(f, () -> checkFixture(f)));
  }

  /**
   * Every subagent with a kept entry has exactly one row; depth matches the path; the parent agent,
   * when given, is itself a subagent of the session; and the rows are in tree order (a subagent
   * comes after its parent).
   */
  private static void checkFixture(String fixture) throws IOException {
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      List<SubagentRow> rows = rows(s);
      List<String> seen = new ArrayList<>();
      for (SubagentRow r : rows) {
        assertThat(r.sessionId()).isEqualTo(s.id());
        assertThat(r.entryUuid()).isNotNull();
        assertThat(r.depth()).isGreaterThanOrEqualTo(1);
        assertThat(r.path().split("/")).hasSize(r.depth());
        assertThat(r.path()).endsWith(r.agentId());
        assertThat(seen).doesNotContain(r.agentId());
        if (r.parentAgentId() != null) {
          assertThat(s.agents()).containsKey(r.parentAgentId());
          assertThat(seen).contains(r.parentAgentId());
        } else {
          assertThat(r.depth()).isEqualTo(1);
        }
        seen.add(r.agentId());
      }
      assertThat(seen)
          .hasSameElementsAs(
              s.agents().keySet().stream()
                  .filter(id -> s.entries().stream().anyMatch(e -> id.equals(e.agentId())))
                  .toList());
    }
  }

  /**
   * Token invariant: the subagents' rows plus the main agent's turns equal all the turns of the
   * session.
   */
  @TestFactory
  java.util.stream.Stream<DynamicTest> tokensSumToSessionTotal() {
    return Corpus.fixtures().stream().map(f -> DynamicTest.dynamicTest(f, () -> checkTokens(f)));
  }

  private static void checkTokens(String fixture) throws IOException {
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      List<ToolCall> calls = ToolCalls.pair(s);
      long[] total = new long[4];
      long[] main = new long[4];
      for (AssistantTurn t : AssistantTurns.group(s, calls)) {
        add(total, t.usage());
        if (t.agentId() == null) {
          add(main, t.usage());
        }
      }
      long[] sub = new long[4];
      for (SubagentRow r : rows(s)) {
        sub[0] += r.inputTokens();
        sub[1] += r.outputTokens();
        sub[2] += r.cacheReadTokens();
        sub[3] += r.cacheCreationTokens();
      }
      for (int i = 0; i < 4; i++) {
        assertThat(sub[i] + main[i]).as("token column %d of %s", i, s.id()).isEqualTo(total[i]);
      }
    }
  }

  private static void add(long[] acc, TokenUsage u) {
    acc[0] += u.input();
    acc[1] += u.output();
    acc[2] += u.cacheRead();
    acc[3] += u.cacheCreation();
  }

  @Test
  void realFixtureWithSubagentsHasRows() throws IOException {
    List<SubagentRow> rows = new ArrayList<>();
    for (Session s : GoldenHarness.sessions("real-07-1159a48f", null)) {
      rows.addAll(rows(s));
    }
    assertThat(rows).isNotEmpty();
    assertThat(rows).allSatisfy(r -> assertThat(r.toolCount()).isGreaterThanOrEqualTo(0));
    assertThat(rows).anySatisfy(r -> assertThat(r.parentToolUseId()).isNotNull());
  }

  @Test
  void promptHeadIsTruncatedToMax() {
    assertThat(SubagentTreeExtractor.head(null)).isNull();
    assertThat(SubagentTreeExtractor.head("short")).isEqualTo("short");
    String long300 = "x".repeat(SubagentTreeExtractor.PROMPT_HEAD_MAX);
    assertThat(SubagentTreeExtractor.head(long300 + "tail")).isEqualTo(long300);
    String emoji = "😀".repeat(SubagentTreeExtractor.PROMPT_HEAD_MAX);
    assertThat(SubagentTreeExtractor.head(emoji + "tail"))
        .isEqualTo("😀".repeat(SubagentTreeExtractor.PROMPT_HEAD_MAX));
  }
}
