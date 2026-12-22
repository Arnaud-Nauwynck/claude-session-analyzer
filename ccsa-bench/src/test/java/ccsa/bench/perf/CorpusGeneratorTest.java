package ccsa.bench.perf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.model.Entry;
import ccsa.core.parse.SessionFileParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CorpusGeneratorTest {

  private static final CorpusGenerator.Spec SPEC = new CorpusGenerator.Spec(6_000_000, 2_000, 7);

  @TempDir Path dir;

  @Test
  void sameSpecGivesTheSameBytes() throws IOException {
    CorpusGenerator.Summary a = CorpusGenerator.generate(dir.resolve("a"), SPEC);
    CorpusGenerator.Summary b = CorpusGenerator.generate(dir.resolve("b"), SPEC);

    assertThat(b).isEqualTo(a);
    assertThat(CorpusGenerator.digest(dir.resolve("b")))
        .isEqualTo(CorpusGenerator.digest(dir.resolve("a")));
    assertThat(a.bytes()).isGreaterThanOrEqualTo(SPEC.targetBytes());
    assertThat(a.toolCalls()).isGreaterThanOrEqualTo(SPEC.targetToolCalls());
  }

  @Test
  void everyLineParsesAndEntryUuidsAreUnique() throws IOException {
    CorpusGenerator.Summary s = CorpusGenerator.generate(dir, SPEC);

    List<Path> files;
    try (Stream<Path> walk = Files.walk(dir.resolve("projects"))) {
      files = walk.filter(p -> p.toString().endsWith(".jsonl")).toList();
    }
    assertThat(files).hasSize(s.files());
    ObjectMapper json = new ObjectMapper();
    Set<String> uuids = new HashSet<>();
    for (Path file : files) {
      List<Entry> entries = new ArrayList<>();
      assertThat(SessionFileParser.parse(file, entries::add).skipped()).isEmpty();
      for (String line : Files.readAllLines(file)) {
        String uuid = json.readTree(line).path("uuid").asText("");
        if (!uuid.isEmpty()) {
          assertThat(uuids.add(uuid)).as("uuid %s in %s", uuid, file).isTrue();
        }
      }
    }
  }

  @Test
  void refusesAForeignDirectoryAndAnImpossibleDensity() throws IOException {
    Files.createDirectories(dir.resolve("projects"));

    assertThatThrownBy(() -> CorpusGenerator.generate(dir, SPEC)).isInstanceOf(IOException.class);
    assertThatThrownBy(() -> new CorpusGenerator.Spec(1000, 1000, 1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void thresholdsReportWhatExceedsThem() throws IOException {
    ObjectMapper json = new ObjectMapper();
    String results =
        "{\"ingest\":{\"seconds\":200,\"dbToRawRatio\":0.05},"
            + "\"grid\":[{\"name\":\"q\",\"p95Ms\":400}]}";
    String limits = "{\"ingestMaxSeconds\":180,\"dbMaxRatio\":0.1,\"gridP95MaxMs\":300";

    assertThat(PerfMain.violations(json.readTree(results), json.readTree(limits + "}")))
        .hasSize(2);
    assertThat(
            PerfMain.violations(
                json.readTree(results),
                json.readTree(limits + ",\"overrides\":{\"q p95 ms\":500}}")))
        .singleElement()
        .asString()
        .startsWith("ingest seconds");
  }
}
