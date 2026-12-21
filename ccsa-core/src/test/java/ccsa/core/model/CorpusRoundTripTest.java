package ccsa.core.model;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.parse.ParseResult;
import ccsa.core.parse.SessionFileParser;
import ccsa.fixtures.Corpus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Round-trip over the whole redacted corpus: every entry is rebuilt from its typed model with
 * {@link Entry#toJson()} and compared with the source line as a JSON tree. Writes a per-file report
 * to {@code target/corpus-roundtrip.txt}.
 */
class CorpusRoundTripTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int MAX_DIFFS_SHOWN = 20;

  @Test
  void everyCorpusEntryRoundTripsThroughTheTypedModel() throws IOException {
    StringBuilder report = new StringBuilder();
    List<String> failures = new ArrayList<>();
    long totalLines = 0;
    long totalEntries = 0;
    long totalSkipped = 0;

    for (String fixture : Corpus.fixtures()) {
      for (Path file : jsonlFiles(Corpus.path(fixture))) {
        FileReport r = roundTrip(file);
        totalLines += r.lines;
        totalEntries += r.roundTripped;
        totalSkipped += r.skipped;
        report.append(
            String.format(
                "%s lines=%d entries=%d roundTripped=%d skipped=%d pending=%d mismatches=%d%n",
                fixture + "/" + Corpus.path(fixture).relativize(file),
                r.lines,
                r.entries,
                r.roundTripped,
                r.skipped,
                r.pending,
                r.mismatches.size()));
        for (String m : r.mismatches) {
          failures.add(fixture + "/" + Corpus.path(fixture).relativize(file) + ": " + m);
        }
      }
    }
    report.append(
        String.format(
            "TOTAL lines=%d roundTripped=%d skipped=%d mismatches=%d%n",
            totalLines, totalEntries, totalSkipped, failures.size()));
    report.append(
        "pending = non-blank lines with no terminating newline (truncated tail, not parsed)%n"
            .replace("%n", System.lineSeparator()));
    Path out = Path.of("target", "corpus-roundtrip.txt");
    Files.createDirectories(out.getParent());
    Files.writeString(out, report.toString());

    assertThat(failures).as("round-trip mismatches (first %d)", MAX_DIFFS_SHOWN).isEmpty();
    assertThat(totalEntries).isPositive();
  }

  /** Round-trips every entry of one file; returns counts and one message per mismatch. */
  private static FileReport roundTrip(Path file) throws IOException {
    List<Entry> entries = new ArrayList<>();
    ParseResult result = SessionFileParser.parse(file, entries::add);
    FileReport r = new FileReport();
    r.lines =
        Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(l -> !l.isBlank()).count();
    r.entries = entries.size();
    r.skipped = result.skipped().size();
    r.pending = r.lines - r.entries - r.skipped;
    // Read through the Path API: corpus files may be inside a jar (zip filesystem), where
    // Path.toFile() is not supported.
    byte[] content = Files.readAllBytes(file);
    {
      for (Entry e : entries) {
        int start = Math.toIntExact(e.pos().byteOffset());
        byte[] bytes = Arrays.copyOfRange(content, start, start + e.pos().byteLength());
        JsonNode expected = MAPPER.readTree(bytes);
        ObjectNode actual = e.toJson();
        List<String> diffs = new ArrayList<>();
        diff("", expected, actual, diffs);
        if (diffs.isEmpty()) {
          r.roundTripped++;
        } else {
          String head = "line " + e.pos().lineNo() + " (" + e.header().type() + ")";
          for (String d : diffs) {
            if (r.mismatches.size() < MAX_DIFFS_SHOWN) {
              r.mismatches.add(head + " " + d);
            }
          }
        }
      }
    }
    return r;
  }

  /** Structural JSON comparison; key order does not matter. */
  static void diff(String path, JsonNode expected, JsonNode actual, List<String> out) {
    if (expected == null || actual == null) {
      if (expected != actual) {
        out.add(path + ": expected " + expected + " but was " + actual);
      }
      return;
    }
    if (expected.isObject() && actual.isObject()) {
      Map<String, JsonNode> e = new TreeMap<>();
      expected.fields().forEachRemaining(f -> e.put(f.getKey(), f.getValue()));
      Map<String, JsonNode> a = new TreeMap<>();
      actual.fields().forEachRemaining(f -> a.put(f.getKey(), f.getValue()));
      for (String k : e.keySet()) {
        diff(path + "/" + k, e.get(k), a.get(k), out);
      }
      for (String k : a.keySet()) {
        if (!e.containsKey(k)) {
          out.add(path + "/" + k + ": unexpected field with value " + a.get(k));
        }
      }
    } else if (expected.isArray() && actual.isArray()) {
      if (expected.size() != actual.size()) {
        out.add(path + ": expected " + expected.size() + " elements but was " + actual.size());
      }
      Iterator<JsonNode> ei = expected.elements();
      Iterator<JsonNode> ai = actual.elements();
      int i = 0;
      while (ei.hasNext() && ai.hasNext()) {
        diff(path + "[" + i++ + "]", ei.next(), ai.next(), out);
      }
    } else if (expected.isNumber() && actual.isNumber()) {
      // Number formatting may differ (int vs long, 10 vs 10.0): compare the numeric value.
      if (expected.decimalValue().compareTo(actual.decimalValue()) != 0) {
        out.add(path + ": expected " + expected + " but was " + actual);
      }
    } else if (!expected.equals(actual)) {
      out.add(path + ": expected " + expected + " but was " + actual);
    }
  }

  private static List<Path> jsonlFiles(Path root) throws IOException {
    try (Stream<Path> s = Files.walk(root)) {
      return s.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList();
    }
  }

  private static final class FileReport {
    long lines;
    long entries;
    long roundTripped;
    long skipped;
    long pending;
    final List<String> mismatches = new ArrayList<>();
  }
}
