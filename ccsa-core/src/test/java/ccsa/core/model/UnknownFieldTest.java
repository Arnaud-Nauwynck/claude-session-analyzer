package ccsa.core.model;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.drift.DriftReport;
import ccsa.core.drift.DriftReport.Finding;
import ccsa.core.drift.DriftReport.Kind;
import ccsa.core.parse.SessionFileParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fields this model does not map must survive {@link Entry#toJson()} unchanged, and the drift scan
 * must report them as unknown for their CC version.
 */
class UnknownFieldTest {

  @TempDir Path dir;

  private static final String LINE =
      "{\"type\":\"user\",\"uuid\":\"u1\",\"sessionId\":\"s\",\"version\":\"2.9.9\","
          + "\"futureTopLevel\":{\"a\":[1,2]},\"message\":{\"role\":\"user\",\"content\":"
          + "[{\"type\":\"text\",\"text\":\"hi\",\"futureBlockField\":true}],\"futureMsg\":\"x\"}}";

  @Test
  void unknownFieldsSurviveToJsonAndAreReportedAsDrift() throws IOException {
    Path f = dir.resolve("projects/p/s.jsonl");
    Files.createDirectories(f.getParent());
    Files.writeString(f, LINE + "\n", StandardCharsets.UTF_8);

    List<Entry> entries = new ArrayList<>();
    DriftReport report = new DriftReport();
    report.recordFile(
        SessionFileParser.parse(
            f,
            e -> {
              entries.add(e);
              report.recordEntry(e);
            }));

    assertThat(entries).hasSize(1);
    var expected = new ObjectMapper().readTree(LINE);
    assertThat(entries.get(0).toJson()).isEqualTo(expected);

    var v = report.byVersion().get("2.9.9");
    assertThat(v.get(new Finding(Kind.FIELD, "user.futureTopLevel")).example()).isEqualTo("object");
    assertThat(v.get(new Finding(Kind.FIELD, "user.message.futureMsg")).example())
        .isEqualTo("string(1)");
    assertThat(v.keySet()).doesNotContain(new Finding(Kind.FIELD, "user.uuid"));
  }
}
