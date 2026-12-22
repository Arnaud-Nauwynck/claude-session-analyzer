package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanExtractorTest {

  private static final String SID = "66666666-0000-4000-8000-000000000001";

  @TempDir Path dir;

  /** A session with three ExitPlanMode calls: accepted, rejected by the user, and errored. */
  private static final String SESSION_LINES =
      String.join(
          "\n",
          user("u0", null, "make a plan", "2026-01-01T10:00:00.000Z"),
          toolUse("a1", "msg_1", "toolu_ok", "Plan A", "2026-01-01T10:01:00.000Z"),
          toolResult(
              "r1", "toolu_ok", "User has approved your plan.", false, "2026-01-01T10:02:00.000Z"),
          toolUse("a2", "msg_2", "toolu_no", "Plan B", "2026-01-01T10:03:00.000Z"),
          toolResult(
              "r2",
              "toolu_no",
              "The user doesn't want to proceed with this tool use.",
              true,
              "2026-01-01T10:04:00.000Z"),
          toolUse("a3", "msg_3", "toolu_err", "Plan C", "2026-01-01T10:05:00.000Z"),
          toolResult("r3", "toolu_err", "boom", true, "2026-01-01T10:06:00.000Z"));

  private static String entry(String uuid, String parent, String type, String message, String ts) {
    return "{\"parentUuid\": "
        + (parent == null ? "null" : "\"" + parent + "\"")
        + ", \"isSidechain\": false, \"userType\": \"external\", \"cwd\": \"/home/user/proj\", "
        + "\"sessionId\": \""
        + SID
        + "\", \"version\": \"2.1.354\", \"gitBranch\": \"main\", \"type\": \""
        + type
        + "\", \"message\": "
        + message
        + ", \"uuid\": \""
        + uuid
        + "\", \"timestamp\": \""
        + ts
        + "\"}";
  }

  private static String user(String uuid, String parent, String text, String ts) {
    return entry(uuid, parent, "user", "{\"role\": \"user\", \"content\": \"" + text + "\"}", ts);
  }

  private static String toolUse(String uuid, String msgId, String toolId, String plan, String ts) {
    String msg =
        "{\"id\": \""
            + msgId
            + "\", \"type\": \"message\", \"role\": \"assistant\", \"model\": \"claude-sonnet-5-6\", "
            + "\"content\": [{\"type\": \"tool_use\", \"id\": \""
            + toolId
            + "\", \"name\": \"ExitPlanMode\", \"input\": {\"plan\": \""
            + plan
            + "\"}}], \"stop_reason\": null, \"usage\": {\"input_tokens\": 1, \"output_tokens\": 1}}";
    return entry(uuid, null, "assistant", msg, ts);
  }

  private static String toolResult(
      String uuid, String toolId, String text, boolean isError, String ts) {
    String msg =
        "{\"role\": \"user\", \"content\": [{\"type\": \"tool_result\", \"tool_use_id\": \""
            + toolId
            + "\", \"content\": \""
            + text
            + "\", \"is_error\": "
            + isError
            + "}]}";
    return entry(uuid, null, "user", msg, ts);
  }

  private List<PlanRow> rowsOf(String content, List<PlanFile> planFiles) throws IOException {
    Path file = dir.resolve(SID + ".jsonl");
    Files.writeString(file, content + "\n");
    Session s = SessionAssembler.assemble(SID, List.of(SourceFile.read(file)));
    return new PlanExtractor().extract(s, GoldenHarness.CTX.withPlanFiles(planFiles)).toList();
  }

  @Test
  void acceptedAndRejectedPlansAreDistinguished() throws IOException {
    List<PlanRow> rows = rowsOf(SESSION_LINES, List.of());
    assertThat(rows)
        .extracting(PlanRow::toolUseId, PlanRow::planText, PlanRow::accepted, PlanRow::planFile)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("toolu_ok", "Plan A", true, null),
            org.assertj.core.groups.Tuple.tuple("toolu_no", "Plan B", false, null),
            org.assertj.core.groups.Tuple.tuple("toolu_err", "Plan C", false, null));
    assertThat(rows).allSatisfy(r -> assertThat(r.sessionId()).isEqualTo(SID));
    assertThat(rows.get(0).entryUuid()).isEqualTo("a1");
    assertThat(rows.get(0).ts()).isEqualTo(Instant.parse("2026-01-01T10:01:00Z"));
  }

  @Test
  void callWithoutPlanTextHasNullPlan() throws IOException {
    String content =
        entry(
            "a9",
            null,
            "assistant",
            "{\"id\": \"msg_9\", \"type\": \"message\", \"role\": \"assistant\", \"model\": \"m\", "
                + "\"content\": [{\"type\": \"tool_use\", \"id\": \"toolu_empty\", \"name\": \"ExitPlanMode\", "
                + "\"input\": {}}], \"stop_reason\": null, \"usage\": {\"input_tokens\": 1, \"output_tokens\": 1}}",
            "2026-01-01T10:09:00.000Z");
    List<PlanRow> rows = rowsOf(content, List.of());
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).planText()).isNull();
    assertThat(rows.get(0).accepted()).isFalse();
    assertThat(rows.get(0).planFile()).isNull();
  }

  @Test
  void matchPrefersExactThenNormalizedThenNearestMtime() {
    Instant ts = Instant.parse("2026-01-01T10:00:00Z");
    PlanFile farExact = new PlanFile("/p/far.md", ts.plusSeconds(600), "Plan\nA");
    PlanFile nearExact = new PlanFile("/p/near.md", ts.minusSeconds(5), "Plan\nA");
    PlanFile nearNormalized = new PlanFile("/p/norm.md", ts, "Plan A ");
    List<PlanFile> files = List.of(nearNormalized, farExact, nearExact);

    // exact equality wins over a closer normalized-equal file; among exact, the nearest mtime
    assertThat(PlanExtractor.matchPlanFile("Plan\nA", ts, files)).isEqualTo("/p/near.md");
    // no exact match: normalized equality
    assertThat(PlanExtractor.matchPlanFile("Plan A", ts, files)).isEqualTo("/p/norm.md");
    // no content match at all
    assertThat(PlanExtractor.matchPlanFile("Other", ts, files)).isNull();
    // no plan text, or no files
    assertThat(PlanExtractor.matchPlanFile(null, ts, files)).isNull();
    assertThat(PlanExtractor.matchPlanFile("Plan A", ts, List.of())).isNull();
  }

  @Test
  void matchTiesGoToSmallerPath() {
    Instant ts = Instant.parse("2026-01-01T10:00:00Z");
    List<PlanFile> files =
        List.of(new PlanFile("/p/b.md", ts, "x"), new PlanFile("/p/a.md", ts, "x"));
    assertThat(PlanExtractor.matchPlanFile("x", ts, files)).isEqualTo("/p/a.md");
  }

  @Test
  void planFileIsMatchedInExtractorRows() throws IOException {
    String plan = "Plan A";
    List<PlanFile> files =
        List.of(
            new PlanFile(
                "/home/user/.claude/plans/x.md", Instant.parse("2026-01-01T10:00:59Z"), plan));
    List<PlanRow> rows = rowsOf(SESSION_LINES, files);
    assertThat(rows.get(0).planFile()).isEqualTo("/home/user/.claude/plans/x.md");
    assertThat(rows.get(1).planFile()).isNull();
  }

  @Test
  void normalizeCollapsesWhitespace() {
    assertThat(PlanExtractor.normalize("  a \n\t b  ")).isEqualTo("a b");
    assertThat(PlanExtractor.normalize(null)).isEmpty();
  }
}
