package ccsa.server.api;

import ccsa.core.model.Entry;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TmpParseMeasureTest {

  @TempDir Path dir;

  @Test
  void measure() throws Exception {
    Path file = dir.resolve("s1.jsonl");
    String text = "lorem ipsum ".repeat(300);
    try (BufferedWriter w = Files.newBufferedWriter(file)) {
      long bytes = 0;
      for (int i = 0; bytes < 50L * 1024 * 1024; i++) {
        String line =
            "{\"type\":\"assistant\",\"uuid\":\"u"
                + i
                + "\",\"sessionId\":\"s1\",\"timestamp\":\"2026-12-20T10:00:00Z\",\"message\":"
                + "{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\""
                + text
                + "\"}]}}\n";
        w.write(line);
        bytes += line.length();
      }
    }
    for (int run = 0; run < 4; run++) {
      long t0 = System.nanoTime();
      List<Entry> entries = new ArrayList<>();
      SessionFileParser.parse(file, entries::add);
      SessionAssembler.assemble("s1", List.of(new SourceFile(file, entries)));
      System.out.println(
          "MEASURE parse ms=" + (System.nanoTime() - t0) / 1_000_000 + " n=" + entries.size());
    }
  }
}
