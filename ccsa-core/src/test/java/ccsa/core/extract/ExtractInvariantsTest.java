package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.TokenUsage;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.UserEntry;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Properties that must hold for every session of every corpus fixture. */
class ExtractInvariantsTest {

  @TestFactory
  Stream<DynamicTest> invariantsHoldOnEveryFixture() {
    return Corpus.fixtures().stream().map(f -> DynamicTest.dynamicTest(f, () -> checkFixture(f)));
  }

  private static void checkFixture(String fixture) throws IOException {
    List<Extractor<?>> extractors = ExtractorRegistry.load().all();
    for (Session s : GoldenHarness.sessions(fixture, null)) {
      noDuplicateUuids(s);
      tokenTotalsCountEachMessageOnce(s);
      everyToolResultPairsOrIsOrphan(s);
      everyRowHasSessionIdAndEntryUuid(s, extractors);
    }
  }

  /** No two entries of a session share a uuid. */
  private static void noDuplicateUuids(Session s) {
    Set<String> seen = new HashSet<>();
    for (SessionEntry se : s.entries()) {
      String uuid = se.entry().uuid();
      if (uuid != null) {
        assertThat(seen.add(uuid)).as("duplicate uuid %s in %s", uuid, s.id()).isTrue();
      }
    }
  }

  /**
   * The token totals of the turns equal the sum over distinct {@code message.id}s, taken from the
   * raw assistant entries (not from the turn grouping).
   */
  private static void tokenTotalsCountEachMessageOnce(Session s) {
    Map<String, TokenUsage> distinct = new HashMap<>();
    for (SessionEntry se : s.entries()) {
      if (se.entry() instanceof AssistantEntry a && a.message().id() != null) {
        distinct.putIfAbsent(keyOf(se.agentId(), a.message().id()), a.message().usage());
      }
    }
    List<ToolCall> calls = ToolCalls.pair(s);
    TokenUsage fromTurns = TokenUsage.ZERO;
    for (AssistantTurn t : AssistantTurns.group(s, calls)) {
      if (t.messageId() != null) {
        fromTurns = add(fromTurns, t.usage());
      }
    }
    TokenUsage expected = TokenUsage.ZERO;
    for (TokenUsage u : distinct.values()) {
      expected = add(expected, u);
    }
    assertThat(fromTurns).as("token totals of %s", s.id()).isEqualTo(expected);
  }

  /**
   * Every tool_result of the session is paired with a call (by id and entry), a call without a use
   * is orphan, and an unanswered use is orphan.
   */
  private static void everyToolResultPairsOrIsOrphan(Session s) {
    List<ToolCall> calls = ToolCalls.pair(s);
    for (SessionEntry se : s.entries()) {
      if (!(se.entry() instanceof UserEntry u)) {
        continue;
      }
      for (ContentBlock b : u.message().content()) {
        if (b instanceof ToolResultBlock r) {
          assertThat(calls)
              .as("result %s in %s", r.toolUseId(), s.id())
              .anyMatch(
                  c -> r.toolUseId().equals(c.toolUseId()) && u.uuid().equals(c.resultEntryUuid()));
        }
      }
    }
    for (ToolCall c : calls) {
      if (c.name() == null) {
        assertThat(c.status()).as("orphan result in %s", s.id()).isEqualTo(ToolCall.Status.ORPHAN);
        assertThat(c.result()).isNotNull();
      } else if (c.result() == null) {
        assertThat(c.status()).as("unanswered use in %s", s.id()).isNotEqualTo(ToolCall.Status.OK);
      }
    }
  }

  /** Every row of every registered extractor carries a non-null sessionId and entryUuid. */
  private static void everyRowHasSessionIdAndEntryUuid(Session s, List<Extractor<?>> extractors) {
    for (Extractor<?> e : extractors) {
      List<?> rows = e.extract(s, GoldenHarness.CTX).toList();
      for (Object row : rows) {
        for (String name : List.of("sessionId", "entryUuid")) {
          assertThat(componentValue(row, name))
              .as("%s row %s in %s", e.id(), name, s.id())
              .isNotNull();
        }
      }
    }
  }

  private static Object componentValue(Object row, String name) {
    try {
      for (RecordComponent rc : row.getClass().getRecordComponents()) {
        if (rc.getName().equals(name)) {
          return rc.getAccessor().invoke(row);
        }
      }
      throw new AssertionError("row has no component " + name);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static String keyOf(String agentId, String messageId) {
    return (agentId == null ? "" : agentId) + "|" + messageId;
  }

  private static TokenUsage add(TokenUsage a, TokenUsage b) {
    return new TokenUsage(
        a.input() + b.input(),
        a.output() + b.output(),
        a.cacheRead() + b.cacheRead(),
        a.cacheCreation() + b.cacheCreation());
  }
}
