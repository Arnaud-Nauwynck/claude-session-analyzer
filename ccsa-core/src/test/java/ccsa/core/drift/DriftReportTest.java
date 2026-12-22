package ccsa.core.drift;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.drift.DriftReport.Finding;
import ccsa.core.drift.DriftReport.Kind;
import ccsa.core.parse.SessionFileParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DriftReportTest {

  @TempDir Path dir;

  private static final String KNOWN_USER =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"version\":\"2.0.1\",\"sessionId\":\"s\","
          + "\"message\":{\"role\":\"user\",\"content\":\"hi\"}}";
  private static final String UNKNOWN_TYPE =
      "{\"type\":\"file-history-snapshot\",\"messageId\":\"m\",\"version\":\"2.0.1\"}";
  private static final String UNKNOWN_FIELD_AND_BLOCK =
      "{\"type\":\"user\",\"uuid\":\"u2\",\"version\":\"2.0.1\",\"newThing\":{\"a\":1},"
          + "\"message\":{\"role\":\"user\",\"content\":["
          + "{\"type\":\"text\",\"text\":\"x\"},{\"type\":\"server_tool_use\",\"id\":\"t\"}]}}";
  private static final String UNKNOWN_MESSAGE_FIELD =
      "{\"type\":\"assistant\",\"uuid\":\"a1\",\"version\":\"2.1.0\","
          + "\"message\":{\"role\":\"assistant\",\"content\":\"yo\",\"extra\":\"secret text\"}}";

  private Path write(String rel, String... lines) throws IOException {
    Path f = dir.resolve(rel);
    Files.createDirectories(f.getParent());
    Files.write(f, String.join("\n", lines).concat("\n").getBytes(StandardCharsets.UTF_8));
    return f;
  }

  private static DriftReport reportOf(Path file) throws IOException {
    DriftReport r = new DriftReport();
    r.recordFile(SessionFileParser.parse(file, r::recordEntry));
    return r;
  }

  @Test
  void unknownTypeAndFieldAreReportedUnderTheirVersion() throws IOException {
    Path f =
        write(
            "projects/p/s.jsonl",
            KNOWN_USER,
            UNKNOWN_TYPE,
            UNKNOWN_FIELD_AND_BLOCK,
            UNKNOWN_MESSAGE_FIELD);
    DriftReport r = reportOf(f);

    assertThat(r.hasDrift()).isTrue();
    var v201 = r.byVersion().get("2.0.1");
    assertThat(v201.get(new Finding(Kind.ENTRY_TYPE, "file-history-snapshot")).count())
        .isEqualTo(1);
    assertThat(v201.get(new Finding(Kind.ENTRY_TYPE, "file-history-snapshot")).first().lineNo())
        .isEqualTo(2);
    assertThat(v201.get(new Finding(Kind.FIELD, "user.newThing")).example()).isEqualTo("object");
    assertThat(v201.get(new Finding(Kind.BLOCK_TYPE, "server_tool_use")).count()).isEqualTo(1);

    var v210 = r.byVersion().get("2.1.0");
    assertThat(v210.keySet()).containsExactly(new Finding(Kind.FIELD, "assistant.message.extra"));
    // Example values are shapes only: the text "secret text" must never be rendered.
    assertThat(r.renderText(dir)).doesNotContain("secret text");
    assertThat(v210.get(new Finding(Kind.FIELD, "assistant.message.extra")).example())
        .isEqualTo("string(11)");
  }

  @Test
  void acknowledgedEntryTypeIsReportedButIsNotDrift() throws IOException {
    Path f = write("projects/p/ack.jsonl", KNOWN_USER, UNKNOWN_TYPE);
    DriftReport r = reportOf(f);

    assertThat(r.hasDrift()).isFalse();
    assertThat(r.byVersion().get("2.0.1").keySet())
        .containsExactly(new Finding(Kind.ENTRY_TYPE, "file-history-snapshot"));
    assertThat(r.renderText(dir)).contains("file-history-snapshot").contains("acknowledged");
    assertThat(r.renderText(dir)).contains("drift: none");
  }

  @Test
  void newEntryTypeIsDriftEvenWhenAcknowledgedTypesArePresent() throws IOException {
    Path f =
        write(
            "projects/p/mixed.jsonl",
            UNKNOWN_TYPE,
            "{\"type\":\"ccsa_drift_probe_unknown\",\"uuid\":\"d\",\"version\":\"2.0.1\"}");
    DriftReport r = reportOf(f);

    assertThat(r.hasDrift()).isTrue();
    String probeLine =
        r.renderText(dir)
            .lines()
            .filter(l -> l.contains("ccsa_drift_probe_unknown"))
            .findFirst()
            .orElseThrow();
    assertThat(probeLine).doesNotContain("acknowledged");
  }

  @Test
  void acknowledgedFieldsAndBlockTypesAreReportedButAreNotDrift() throws IOException {
    Path f =
        write(
            "projects/p/acked.jsonl",
            "{\"type\":\"user\",\"uuid\":\"u3\",\"version\":\"2.1.0\",\"sandboxed\":true,"
                + "\"message\":{\"role\":\"user\",\"content\":["
                + "{\"type\":\"tool_addition\",\"x\":1}]}}");
    DriftReport r = reportOf(f);

    assertThat(r.hasDrift()).isFalse();
    assertThat(r.byVersion().get("2.1.0").keySet())
        .containsExactlyInAnyOrder(
            new Finding(Kind.FIELD, "user.sandboxed"),
            new Finding(Kind.BLOCK_TYPE, "tool_addition"));
    assertThat(r.renderText(dir)).contains("drift: none");
  }

  @Test
  void unacknowledgedFieldOnKnownTypeIsStillDrift() throws IOException {
    Path f =
        write(
            "projects/p/unacked.jsonl",
            "{\"type\":\"user\",\"uuid\":\"u4\",\"version\":\"2.1.0\",\"sandboxed\":true,"
                + "\"brandNewField\":1,\"message\":{\"role\":\"user\",\"content\":\"hi\"}}");
    DriftReport r = reportOf(f);

    assertThat(r.hasDrift()).isTrue();
    assertThat(DriftReport.isAcknowledged(new Finding(Kind.FIELD, "user.sandboxed"))).isTrue();
    assertThat(DriftReport.isAcknowledged(new Finding(Kind.FIELD, "user.brandNewField"))).isFalse();
  }

  @Test
  void knownEntriesProduceNoDrift() throws IOException {
    Path f = write("projects/p/clean.jsonl", KNOWN_USER);
    DriftReport r = reportOf(f);
    assertThat(r.hasDrift()).isFalse();
    assertThat(r.renderText(dir)).contains("drift: none");
  }

  @Test
  void mergingPartsGivesTheSameReportAsScanningTheWhole() throws IOException {
    write("projects/p/a.jsonl", KNOWN_USER, UNKNOWN_TYPE);
    write("projects/p/b.jsonl", UNKNOWN_FIELD_AND_BLOCK, UNKNOWN_MESSAGE_FIELD);

    DriftReport whole = DriftScanner.scan(dir);
    DriftReport a = reportOf(dir.resolve("projects/p/a.jsonl"));
    DriftReport b = reportOf(dir.resolve("projects/p/b.jsonl"));
    DriftReport merged = a.merge(b);

    assertThat(merged.files()).isEqualTo(2);
    assertThat(merged.entries()).isEqualTo(whole.entries());
    assertThat(merged.renderText(dir)).isEqualTo(whole.renderText(dir));
    assertThat(merged.renderJson(dir)).isEqualTo(whole.renderJson(dir));
    // Merge order does not matter.
    assertThat(b.merge(a).renderText(dir)).isEqualTo(whole.renderText(dir));
  }

  @Test
  void renderingIsStableAndSorted() throws IOException {
    write("projects/p/s.jsonl", UNKNOWN_MESSAGE_FIELD, UNKNOWN_FIELD_AND_BLOCK, UNKNOWN_TYPE);
    String first = DriftScanner.scan(dir).renderText(dir);
    String second = DriftScanner.scan(dir).renderText(dir);
    assertThat(first).isEqualTo(second);
    assertThat(first.indexOf("version 2.0.1")).isLessThan(first.indexOf("version 2.1.0"));
    assertThat(first).contains("projects/p/s.jsonl:1");
  }
}
