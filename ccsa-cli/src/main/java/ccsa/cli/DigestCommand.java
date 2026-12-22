package ccsa.cli;

import ccsa.core.digest.DigestRenderer;
import ccsa.core.session.Session;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code ccsa digest}: prints the fact digest (E14) of one session, for example {@code ccsa digest
 * <id> > HANDOFF.md}.
 *
 * <p>Exit codes: 0 success; 1 a file could not be read; 2 usage error or ambiguous session prefix;
 * 3 no session matches.
 */
@Command(
    name = "digest",
    mixinStandardHelpOptions = true,
    description =
        "Print the fact digest of a session (Markdown or JSON)."
            + " Exit codes: 0 ok, 1 read failure, 2 usage error or ambiguous session, 3 no session.")
final class DigestCommand implements Callable<Integer> {

  @Parameters(index = "0", paramLabel = "SESSION", description = "id or prefix")
  String session;

  @Option(names = "--format", defaultValue = "md", description = "md (default) or json")
  String format;

  @Option(
      names = "--config-dir",
      paramLabel = "DIR",
      description = "Claude config directory (default: $CLAUDE_CONFIG_DIR, else ~/.claude)")
  Path configDir;

  @Option(
      names = "--patterns",
      paramLabel = "FILE",
      description =
          "Pattern file (default: the nearest .ccsa/patterns.yaml above the current directory)")
  Path patternsFile;

  @Override
  public Integer call() {
    DigestRenderer.Format f;
    switch (format.toLowerCase(Locale.ROOT)) {
      case "md" -> f = DigestRenderer.Format.MD;
      case "json" -> f = DigestRenderer.Format.JSON;
      default -> {
        System.err.println("ccsa digest: --format must be md or json");
        return 2;
      }
    }
    Path dir = (configDir != null ? configDir : DriftCommand.defaultConfigDir()).toAbsolutePath();
    try {
      SessionLocator.Located located = SessionLocator.find(dir, session);
      Session s = SessionLocator.load(located);
      RunPatterns.Loaded patterns = RunPatterns.load("digest", patternsFile, s);
      if (!patterns.ok()) {
        return patterns.exitCode();
      }
      String text =
          DigestRenderer.render(
              s,
              CliContext.forConfigDir(dir)
                  .withPatterns(patterns.patterns())
                  .withFileRules(patterns.fileRules()),
              f);
      System.out.print(text);
      if (f == DigestRenderer.Format.JSON) {
        System.out.println();
      }
      return 0;
    } catch (SessionLocator.LookupException e) {
      System.err.println("ccsa digest: " + e.getMessage());
      return e.exitCode();
    } catch (IOException e) {
      System.err.println("ccsa digest: " + e.getMessage());
      return 1;
    }
  }
}
