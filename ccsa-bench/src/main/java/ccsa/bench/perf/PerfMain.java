package ccsa.bench.perf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The performance benchmark: generates the synthetic corpus, times a cold {@code ccsa index} with
 * {@code -Xmx1g}, times the grid queries against the server, writes {@code results.json} and checks
 * the thresholds. Run it with {@code ccsa-bench/perf.sh}.
 *
 * <p>Exit codes: 0 done; 1 failure; 2 usage; 3 a threshold was exceeded.
 */
public final class PerfMain {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String USAGE =
      "options: --work DIR --cli-cp FILE --server-cp FILE [--size 5GB] [--tool-calls 1000000]"
          + " [--seed 42] [--iterations 20] [--thresholds FILE] [--generate-only]";

  private PerfMain() {}

  public static void main(String[] args) throws Exception {
    Map<String, String> opts = new HashMap<>();
    for (int i = 0; i < args.length; i++) {
      if (args[i].equals("--generate-only")) {
        opts.put("--generate-only", "true");
      } else if (args[i].startsWith("--") && i + 1 < args.length) {
        opts.put(args[i], args[++i]);
      } else {
        System.err.println(USAGE);
        System.exit(2);
      }
    }
    boolean generateOnly = opts.containsKey("--generate-only");
    if (!opts.containsKey("--work")
        || (!generateOnly
            && !(opts.containsKey("--cli-cp") && opts.containsKey("--server-cp")))) {
      System.err.println(USAGE);
      System.exit(2);
    }
    System.exit(run(opts, generateOnly));
  }

  private static int run(Map<String, String> opts, boolean generateOnly)
      throws IOException, InterruptedException {
    Path work = Path.of(opts.get("--work")).toAbsolutePath();
    Path configDir = work.resolve("claude");
    Path home = work.resolve("ccsa-home");
    Files.createDirectories(work);
    CorpusGenerator.Spec spec =
        new CorpusGenerator.Spec(
            parseSize(opts.getOrDefault("--size", "5GB")),
            Long.parseLong(opts.getOrDefault("--tool-calls", "1000000")),
            Long.parseLong(opts.getOrDefault("--seed", "42")));
    int iterations = Integer.parseInt(opts.getOrDefault("--iterations", "20"));
    if (iterations < 1) {
      throw new IllegalArgumentException("--iterations must be at least 1");
    }

    long t0 = System.nanoTime();
    CorpusGenerator.Summary corpus = CorpusGenerator.generate(configDir, spec);
    System.out.printf(
        "corpus: %d bytes, %d tool calls, %d sessions, %d files (%.0f s)%n",
        corpus.bytes(),
        corpus.toolCalls(),
        corpus.sessions(),
        corpus.files(),
        seconds(t0));
    if (generateOnly) {
      return 0;
    }

    // A cold index and a new server log: nothing left from an earlier run.
    Dirs.delete(home);
    Files.deleteIfExists(work.resolve("server.log"));
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    Path ingestLog = work.resolve("ingest.log");
    ProcessBuilder pb =
        new ProcessBuilder(
            java,
            "-Xmx1g",
            "-XX:+ExitOnOutOfMemoryError",
            "-cp",
            classpath(opts.get("--cli-cp")),
            "ccsa.cli.Main",
            "index",
            "--config-dir",
            configDir.toString(),
            "--home",
            home.toString());
    pb.redirectErrorStream(true).redirectOutput(ingestLog.toFile());
    long start = System.nanoTime();
    int exit = pb.start().waitFor();
    double ingestSeconds = seconds(start);
    if (exit != 0) {
      System.err.println("ccsa index failed with exit code " + exit + "; see " + ingestLog);
      return 1;
    }
    long dbBytes = Dirs.size(home.resolve("db"));
    double mbPerSecond = corpus.bytes() / 1e6 / ingestSeconds;
    double dbRatio = (double) dbBytes / corpus.bytes();
    System.out.printf(
        "ingest: %.1f s, %.1f MB/s, database %d bytes (%.1f%% of raw)%n",
        ingestSeconds, mbPerSecond, dbBytes, 100 * dbRatio);

    List<GridBenchmark.Result> grid =
        GridBenchmark.run(
            java,
            classpath(opts.get("--server-cp")),
            home,
            configDir,
            work.resolve("server.log"),
            iterations);

    ObjectNode results = JSON.createObjectNode();
    ObjectNode c = results.putObject("corpus");
    c.put("bytes", corpus.bytes());
    c.put("toolCalls", corpus.toolCalls());
    c.put("sessions", corpus.sessions());
    c.put("files", corpus.files());
    c.put("seed", spec.seed());
    ObjectNode in = results.putObject("ingest");
    in.put("seconds", ingestSeconds);
    in.put("mbPerSecond", mbPerSecond);
    in.put("dbBytes", dbBytes);
    in.put("dbToRawRatio", dbRatio);
    in.put("archiveBytes", Dirs.size(home.resolve("archive")));
    in.put("processors", Runtime.getRuntime().availableProcessors());
    for (GridBenchmark.Result r : grid) {
      ObjectNode g = results.withArray("/grid").addObject();
      g.put("name", r.name());
      g.put("p50Ms", r.p50());
      g.put("p95Ms", r.p95());
      g.put("maxMs", r.max());
      g.put("lastRow", r.lastRow());
      g.put("timedOut", r.timedOut());
    }

    List<String> violations =
        opts.containsKey("--thresholds")
            ? violations(results, JSON.readTree(Path.of(opts.get("--thresholds")).toFile()))
            : List.of();
    violations.forEach(results.withArray("/violations")::add);
    Path out = work.resolve("results.json");
    JSON.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), results);
    System.out.println("results: " + out);
    summarize(results, violations);
    violations.forEach(v -> System.err.println("THRESHOLD EXCEEDED: " + v));
    return violations.isEmpty() ? 0 : 3;
  }

  /** The exceeded limits. Every limit must be present in the thresholds file. */
  static List<String> violations(JsonNode results, JsonNode limits) {
    List<String> out = new ArrayList<>();
    atMost(out, "ingest seconds", results.at("/ingest/seconds"), limits, "ingestMaxSeconds");
    atMost(out, "database/raw ratio", results.at("/ingest/dbToRawRatio"), limits, "dbMaxRatio");
    for (JsonNode g : results.path("grid")) {
      atMost(out, g.path("name").asText() + " p95 ms", g.path("p95Ms"), limits, "gridP95MaxMs");
    }
    return out;
  }

  private static void atMost(
      List<String> out, String what, JsonNode value, JsonNode limits, String key) {
    // A limit can be overridden for one value: {"overrides": {"<what>": 500}}.
    JsonNode limit = limits.path("overrides").path(what);
    if (limit.isMissingNode()) {
      limit = limits.path(key);
    }
    if (!limit.isNumber() || !value.isNumber()) {
      throw new IllegalArgumentException("no number for " + what + " / threshold " + key);
    }
    if (value.asDouble() > limit.asDouble()) {
      out.add(String.format("%s: %.3f > %s", what, value.asDouble(), limit.asText()));
    }
  }

  /** Appends a Markdown summary to the GitHub Actions step summary, when there is one. */
  private static void summarize(JsonNode results, List<String> violations) throws IOException {
    String file = System.getenv("GITHUB_STEP_SUMMARY");
    if (file == null || file.isBlank()) {
      return;
    }
    StringBuilder b = new StringBuilder("## ccsa performance\n\n");
    b.append(
        String.format(
            "Ingest %.1f s, %.1f MB/s, database %.1f%% of raw%n%n",
            results.at("/ingest/seconds").asDouble(),
            results.at("/ingest/mbPerSecond").asDouble(),
            100 * results.at("/ingest/dbToRawRatio").asDouble()));
    b.append("| query | p50 ms | p95 ms |\n|---|---:|---:|\n");
    for (JsonNode g : results.path("grid")) {
      b.append(
          String.format(
              "| %s | %.1f | %.1f |%n",
              g.path("name").asText(),
              g.path("p50Ms").asDouble(),
              g.path("p95Ms").asDouble()));
    }
    violations.forEach(v -> b.append("\n- exceeded: ").append(v));
    Files.writeString(
        Path.of(file),
        b.append('\n'),
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
  }

  /**
   * A classpath in which an entry ending in {@code .cp} stands for the content of that file, as
   * written by {@code dependency:build-classpath}.
   */
  private static String classpath(String value) throws IOException {
    List<String> entries = new ArrayList<>();
    for (String entry : value.split(File.pathSeparator)) {
      entries.add(entry.endsWith(".cp") ? Files.readString(Path.of(entry)).strip() : entry);
    }
    return String.join(File.pathSeparator, entries);
  }

  /** Parses {@code 5GB}, {@code 200MB} (decimal units) or a plain number of bytes. */
  static long parseSize(String s) {
    String u = s.strip().toUpperCase(java.util.Locale.ROOT);
    long unit = 1;
    if (u.endsWith("GB")) {
      unit = 1_000_000_000L;
    } else if (u.endsWith("MB")) {
      unit = 1_000_000L;
    }
    return Math.multiplyExact(Long.parseLong(unit == 1 ? u : u.substring(0, u.length() - 2)), unit);
  }

  private static double seconds(long since) {
    return (System.nanoTime() - since) / 1e9;
  }
}
