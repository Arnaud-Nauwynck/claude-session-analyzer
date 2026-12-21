package ccsa.bench;

import ccsa.core.parse.ParseResult;
import ccsa.core.parse.SessionFileParser;
import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Throughput of {@link SessionFileParser#parse} over one large JSONL file built from the redacted
 * corpus. The file is about {@value #TARGET_MIB} MiB and is generated once per trial, outside the
 * timed section.
 *
 * <p>MB/s = score (ops/s) x file bytes / 1e6. The benchmark prints the file size once per trial so
 * the conversion can be checked.
 */
public class ParserBenchmark {

  /** Target size of the generated file. The bead asks for at least 200 MB. */
  static final int TARGET_MIB = 200;

  /** Holds the generated file for one trial. */
  @State(Scope.Benchmark)
  public static class Corpus200 {
    Path file;
    long bytes;

    @Setup(Level.Trial)
    public void setUp() throws IOException {
      file = Files.createTempFile("ccsa-bench-", ".jsonl");
      bytes = concatCorpus(file, TARGET_MIB * 1024L * 1024L);
      System.out.println(
          "[ccsa-bench] input " + file + " = " + bytes + " bytes (" + bytes / 1_000_000.0 + " MB)");
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
      Files.deleteIfExists(file);
    }
  }

  /** Steady state: JIT warmed up, several iterations in one JVM. */
  @Benchmark
  @BenchmarkMode(Mode.Throughput)
  @OutputTimeUnit(TimeUnit.SECONDS)
  @Warmup(iterations = 3, time = 5)
  @Measurement(iterations = 5, time = 5)
  @Fork(2)
  public void steadyState(Corpus200 s, Blackhole bh) throws IOException {
    parseOnce(s, bh);
  }

  /** Cold: one measured parse per fresh JVM, no warm-up. */
  @Benchmark
  @BenchmarkMode(Mode.SingleShotTime)
  @Warmup(iterations = 0)
  @Measurement(iterations = 1)
  @Fork(value = 5)
  public void cold(Corpus200 s, Blackhole bh) throws IOException {
    parseOnce(s, bh);
  }

  private static void parseOnce(Corpus200 s, Blackhole bh) throws IOException {
    long[] entries = {0};
    ParseResult r = SessionFileParser.parse(s.file, e -> entries[0]++);
    bh.consume(r);
    bh.consume(entries[0]);
  }

  /**
   * Writes the corpus {@code .jsonl} files, in sorted order and repeated, until {@code target}
   * bytes are written. A file that does not end with a newline (a truncated tail) is left out, so
   * its partial line does not merge with the next file. Returns the bytes written.
   */
  static long concatCorpus(Path out, long target) throws IOException {
    List<Path> sources = new ArrayList<>();
    try (var walk = Files.walk(Corpus.rootPath())) {
      walk.filter(p -> p.toString().endsWith(".jsonl")).sorted().forEach(sources::add);
    }
    List<Path> usable = new ArrayList<>();
    for (Path p : sources) {
      byte[] b = Files.readAllBytes(p);
      if (b.length > 0 && b[b.length - 1] == '\n') {
        usable.add(p);
      }
    }
    if (usable.isEmpty()) {
      throw new IllegalStateException("no newline-terminated .jsonl files in the corpus");
    }
    long written = 0;
    try (OutputStream os = Files.newOutputStream(out)) {
      while (written < target) {
        for (Path p : usable) {
          byte[] b = Files.readAllBytes(p);
          os.write(b);
          written += b.length;
          if (written >= target) {
            break;
          }
        }
      }
    }
    return written;
  }
}
