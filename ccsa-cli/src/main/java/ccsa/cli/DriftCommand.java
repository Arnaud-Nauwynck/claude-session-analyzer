package ccsa.cli;

import ccsa.core.drift.DriftReport;
import ccsa.core.drift.DriftScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ccsa drift}: reports unknown entry types, content block types and fields per Claude Code
 * version. Used by the nightly drift job.
 *
 * <p>Exit codes: 0 no drift; 3 drift found (any unknown entry type, block type or field); 1 the
 * config directory could not be read. Usage errors exit 2 (picocli).
 */
@Command(
    name = "drift",
    mixinStandardHelpOptions = true,
    description =
        "Report schema drift (unknown entry types, block types and fields) per Claude Code version."
            + " Exit codes: 0 no drift, 3 drift found, 1 read failure, 2 usage error.")
final class DriftCommand implements Callable<Integer> {

  static final int EXIT_NO_DRIFT = 0;
  static final int EXIT_DRIFT = 3;
  static final int EXIT_IO_FAILURE = 1;

  @Option(
      names = "--config-dir",
      paramLabel = "DIR",
      description =
          "Claude config directory holding projects/ (default: $CLAUDE_CONFIG_DIR, else ~/.claude)")
  Path configDir;

  @Option(names = "--json", description = "Print the report as JSON")
  boolean json;

  @Override
  public Integer call() {
    Path dir = configDir != null ? configDir : defaultConfigDir();
    DriftReport report;
    try {
      report = DriftScanner.scan(dir);
    } catch (IOException e) {
      System.err.println("ccsa drift: " + e.getMessage());
      return EXIT_IO_FAILURE;
    }
    System.out.print(json ? report.renderJson(dir) : report.renderText(dir));
    return report.hasDrift() ? EXIT_DRIFT : EXIT_NO_DRIFT;
  }

  static Path defaultConfigDir() {
    String env = System.getenv("CLAUDE_CONFIG_DIR");
    if (env != null && !env.isBlank()) {
      return Path.of(env);
    }
    return Path.of(System.getProperty("user.home"), ".claude");
  }
}
