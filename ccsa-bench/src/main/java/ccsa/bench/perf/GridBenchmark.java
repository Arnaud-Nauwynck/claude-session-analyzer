package ccsa.bench.perf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

/**
 * Latency of representative grid requests against a real server process on an indexed database.
 *
 * <p>Every iteration of a case sends a different request (another page or date bound): H2 returns
 * the previous result of an identical query on unchanged data, which would hide the query cost.
 */
final class GridBenchmark {

  private static final int WARMUP = 2;
  private static final Duration QUERY_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration CASE_BUDGET = Duration.ofSeconds(60);
  private static final Duration SETUP_TIMEOUT = Duration.ofMinutes(5);
  private static final Duration REMATCH_TIMEOUT = Duration.ofMinutes(30);
  private static final ObjectMapper JSON = new ObjectMapper();

  private GridBenchmark() {}

  /**
   * Latency of one case, in milliseconds. A case that timed out reports the timeout as its latency
   * and -1 as its row count.
   */
  record Result(String name, double p50, double p95, double max, long lastRow, boolean timedOut) {}

  private record Case(String name, String path, IntFunction<String> body) {}

  /** A date before all data (which starts in mid 2026), so a filter on it keeps every row. */
  private static String allSince(int i) {
    return "\"ts\":{\"filterType\":\"date\",\"type\":\"greaterThan\",\"dateFrom\":\""
        + LocalDate.of(2025, 1, 1).plusDays(i)
        + "\"}";
  }

  private static String body(int start, String sort, String filters, String groupBy) {
    return "{\"startRow\":"
        + start
        + ",\"endRow\":"
        + (start + 100)
        + ",\"sortModel\":["
        + sort
        + "],\"filterModel\":{"
        + filters
        + "}"
        + (groupBy == null ? "" : ",\"groupBy\":[" + groupBy + "]")
        + "}";
  }

  private static String sort(String col, String dir) {
    return "{\"colId\":\"" + col + "\",\"sort\":\"" + dir + "\"}";
  }

  private static String text(String col, String type, String value) {
    return "\""
        + col
        + "\":{\"filterType\":\"text\",\"type\":\""
        + type
        + "\",\"filter\":\""
        + value
        + "\"}";
  }

  private static List<Case> cases(long toolCalls) {
    String e03 = "/api/v1/extracts/E03/query";
    String stats = "/api/v1/stats/patterns/query";
    int deep = (int) Math.max(0, toolCalls / 2);
    int deepest = (int) Math.max(0, toolCalls - 10_000);
    List<Case> cases = new ArrayList<>();
    cases.add(new Case("e03-first-page", e03, i -> body(i * 100, "", "", null)));
    cases.add(new Case("e03-sort-ts", e03, i -> body(i * 100, sort("ts", "desc"), "", null)));
    cases.add(
        new Case("e03-sort-latency", e03, i -> body(i * 100, sort("latencyMs", "desc"), "", null)));
    // Filtered cases move by one row per iteration: they may match only a few hundred rows.
    cases.add(
        new Case(
            "e03-filter-tool",
            e03,
            i -> body(i, sort("ts", "desc"), text("tool", "equals", "Bash"), null)));
    cases.add(
        new Case(
            "e03-filter-errors",
            e03,
            i -> body(i, sort("ts", "desc"), text("status", "equals", "ERROR"), null)));
    cases.add(
        new Case(
            "e03-filter-path",
            e03,
            i -> body(i, "", text("filePath", "contains", "proj-7/src"), null)));
    cases.add(
        new Case(
            "e03-filter-date-number",
            e03,
            i ->
                body(
                    i,
                    sort("resultBytes", "desc"),
                    allSince(i)
                        + ",\"latencyMs\":{\"filterType\":\"number\",\"type\":\"greaterThan\","
                        + "\"filter\":5000}",
                    null)));
    cases.add(new Case("e03-group-tool", e03, i -> body(i, "", "", "\"tool\"")));
    cases.add(new Case("e03-group-tool-status", e03, i -> body(i, "", "", "\"tool\",\"status\"")));
    cases.add(
        new Case("e03-deep-page", e03, i -> body(deep + i * 100, sort("ts", "desc"), "", null)));
    cases.add(
        new Case(
            "e03-deepest-page", e03, i -> body(deepest + i * 100, sort("ts", "asc"), "", null)));
    cases.add(
        new Case(
            "stats-by-pattern",
            stats,
            i -> body(0, sort("calls", "desc"), allSince(i), "\"pattern\"")));
    cases.add(
        new Case(
            "stats-by-project-week",
            stats,
            i -> body(0, sort("errorRate", "desc"), allSince(i), "\"project\",\"week\"")));
    cases.add(
        new Case(
            "stats-one-tool",
            stats,
            i ->
                body(
                    0,
                    sort("latencyP95", "desc"),
                    allSince(i) + "," + text("tool", "equals", "Bash"),
                    "\"pattern\",\"day\"")));
    return cases;
  }

  /** Starts the server on the database of {@code ccsaHome}, times every case and stops it. */
  static List<Result> run(
      String java, String serverClasspath, Path ccsaHome, Path configDir, Path log, int iterations)
      throws IOException, InterruptedException {
    Launcher launcher = new Launcher(java, serverClasspath, ccsaHome, configDir, log);
    Server server = null;
    try (HttpClient http = HttpClient.newHttpClient()) {
      server = launcher.start(http);
      JsonNode first =
          post(http, server.base() + "/api/v1/extracts/E03/query", "{}", SETUP_TIMEOUT);
      long toolCalls = first.path("lastRow").asLong();
      matchPatterns(http, server.base());
      List<Result> results = new ArrayList<>();
      for (Case c : cases(toolCalls)) {
        if (server == null) {
          server = launcher.start(http);
        }
        Result r = time(http, server.base(), c, iterations);
        System.out.printf(
            "grid %-24s p50 %8.1f ms  p95 %8.1f ms  (%d rows)%s%n",
            r.name(), r.p50(), r.p95(), r.lastRow(), r.timedOut() ? "  TIMED OUT" : "");
        results.add(r);
        if (r.timedOut()) {
          // The abandoned query still runs in the server and would slow down the next case.
          server.close();
          server = null;
        }
      }
      return results;
    } finally {
      if (server != null) {
        server.close();
      }
    }
  }

  /** Times one case. It ends early once its requests have used up {@link #CASE_BUDGET}. */
  private static Result time(HttpClient http, String base, Case c, int iterations)
      throws IOException, InterruptedException {
    List<Double> samples = new ArrayList<>();
    long lastRow = 0;
    long spent = 0;
    for (int i = -WARMUP; i < iterations; i++) {
      String body = c.body().apply(i + WARMUP);
      long t0 = System.nanoTime();
      JsonNode page;
      try {
        page = post(http, base + c.path(), body, QUERY_TIMEOUT);
      } catch (HttpTimeoutException e) {
        double limit = QUERY_TIMEOUT.toMillis();
        return new Result(c.name(), limit, limit, limit, -1, true);
      }
      long nanos = System.nanoTime() - t0;
      spent += nanos;
      lastRow = page.path("lastRow").asLong();
      if (page.path("rows").isEmpty()) {
        throw new IOException(c.name() + " returned no row, so it measures nothing: " + body);
      }
      boolean overBudget = spent > CASE_BUDGET.toNanos();
      // A case too slow to finish its warm-up keeps what it measured.
      if (i >= 0 || overBudget) {
        samples.add(nanos / 1e6);
      }
      if (overBudget) {
        break;
      }
    }
    double[] ms = samples.stream().mapToDouble(Double::doubleValue).sorted().toArray();
    return new Result(
        c.name(), percentile(ms, 50), percentile(ms, 95), ms[ms.length - 1], lastRow, false);
  }

  private record Launcher(String java, String classpath, Path ccsaHome, Path configDir, Path log) {

    /** Starts a server on a free loopback port and waits until it is healthy. */
    Server start(HttpClient http) throws IOException, InterruptedException {
      int port;
      try (ServerSocket s = new ServerSocket(0)) {
        port = s.getLocalPort();
      }
      ProcessBuilder pb =
          new ProcessBuilder(
              java,
              "-Xmx1g",
              "-XX:+ExitOnOutOfMemoryError",
              "-cp",
              classpath,
              "ccsa.server.Server",
              "--server.port=" + port,
              "--ccsa.home=" + ccsaHome);
      pb.environment().put("CLAUDE_CONFIG_DIR", configDir.toString());
      pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
      Process process = pb.start();
      // The server must not outlive an interrupted benchmark.
      Thread hook = new Thread(process::destroyForcibly);
      Runtime.getRuntime().addShutdownHook(hook);
      Server server = new Server("http://127.0.0.1:" + port, process, hook);
      try {
        awaitHealth(http, server.base(), process, log);
      } catch (IOException | InterruptedException e) {
        server.close();
        throw e;
      }
      return server;
    }
  }

  private record Server(String base, Process process, Thread hook) {
    void close() throws InterruptedException {
      process.destroy();
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor();
      }
      Runtime.getRuntime().removeShutdownHook(hook);
    }
  }

  /**
   * Creates one pattern per frequent tool and waits for the re-match jobs, so the statistics
   * queries aggregate most of the calls. ({@code ccsa index} alone stores no matches.)
   */
  private static void matchPatterns(HttpClient http, String base)
      throws IOException, InterruptedException {
    long t0 = System.nanoTime();
    for (String tool : List.of("Bash", "Read", "Edit", "Grep")) {
      String pattern =
          JSON.createObjectNode()
              .put("name", "perf-" + tool)
              .put("group", "perf")
              .put("tool", tool)
              .put("syntax", "REGEX")
              .put("expression", ".*")
              .toString();
      JsonNode created = post(http, base + "/api/v1/patterns", pattern, SETUP_TIMEOUT);
      awaitJob(http, base + "/api/v1/jobs/" + created.path("jobId").asLong());
    }
    System.out.printf("pattern re-match: %.1f s%n", (System.nanoTime() - t0) / 1e9);
  }

  private static void awaitJob(HttpClient http, String url)
      throws IOException, InterruptedException {
    long deadline = System.nanoTime() + REMATCH_TIMEOUT.toNanos();
    HttpRequest get = HttpRequest.newBuilder(URI.create(url)).timeout(SETUP_TIMEOUT).build();
    while (System.nanoTime() < deadline) {
      HttpResponse<String> r = http.send(get, HttpResponse.BodyHandlers.ofString());
      String state = JSON.readTree(r.body()).path("state").asText();
      if (state.equals("SUCCEEDED")) {
        return;
      }
      if (r.statusCode() != 200 || state.equals("FAILED")) {
        throw new IOException("re-match job failed: " + r.body());
      }
      Thread.sleep(500);
    }
    throw new IOException("re-match job did not finish: " + url);
  }

  /** Nearest-rank percentile of sorted values. */
  static double percentile(double[] sorted, int percent) {
    int rank = (int) Math.ceil(percent / 100.0 * sorted.length);
    return sorted[Math.max(0, rank - 1)];
  }

  private static void awaitHealth(HttpClient http, String base, Process server, Path log)
      throws IOException, InterruptedException {
    HttpRequest health =
        HttpRequest.newBuilder(URI.create(base + "/actuator/health"))
            .timeout(Duration.ofSeconds(5))
            .build();
    for (int i = 0; i < 600 && server.isAlive(); i++) {
      try {
        if (http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
          return;
        }
      } catch (IOException e) {
        // Not listening yet.
      }
      Thread.sleep(200);
    }
    throw new IOException("the server did not start; see " + log);
  }

  private static JsonNode post(HttpClient http, String url, String body, Duration timeout)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() / 100 != 2) {
      throw new IOException("HTTP " + r.statusCode() + " from " + url + ": " + r.body());
    }
    return JSON.readTree(r.body());
  }
}
