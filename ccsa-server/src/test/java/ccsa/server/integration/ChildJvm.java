package ccsa.server.integration;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Starts {@link IndexerChildMain} in a separate JVM with the test classpath. */
final class ChildJvm {

  private ChildJvm() {}

  /**
   * Starts the child indexer. Surefire runs tests on a manifest-only jar, so the real test
   * classpath comes from {@code surefire.test.class.path} when it is set.
   */
  static Process startIndexer(Path home, Path configDir, long pauseMillisPerSession, Path log)
      throws IOException {
    String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classpath =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    List<String> cmd = new ArrayList<>(List.of(javaBin, "-cp", classpath));
    cmd.add(IndexerChildMain.class.getName());
    cmd.add(home.toString());
    cmd.add(configDir.toString());
    cmd.add(Long.toString(pauseMillisPerSession));
    // Output goes to a file, so the child never blocks on a full pipe while the test waits.
    return new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
  }

  /** Reads the child's log file, returning all lines. */
  static List<String> readAll(Path log) throws IOException {
    List<String> lines = new ArrayList<>();
    try (BufferedReader r =
        new BufferedReader(
            new InputStreamReader(Files.newInputStream(log), StandardCharsets.UTF_8))) {
      String line;
      while ((line = r.readLine()) != null) {
        lines.add(line);
      }
    }
    return lines;
  }
}
