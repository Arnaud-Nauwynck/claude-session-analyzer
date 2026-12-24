package ccsa.cli;

import ccsa.core.Ccsa;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** Root of the {@code ccsa} command line. */
@Command(
    name = "ccsa",
    mixinStandardHelpOptions = true,
    versionProvider = BuildVersion.class,
    description = "Claude Session Analyzer",
    subcommands = {
      DriftCommand.class,
      ExtractCommand.class,
      DigestCommand.class,
      PatternsCommand.class,
      DbCommand.class,
      IndexCommand.class,
      SessionsCommand.class,
      HooksCommand.class
    })
public final class Main implements Callable<Integer> {

  @Override
  public Integer call() {
    CommandLine.usage(this, System.out);
    return 0;
  }

  /** Runs the command line and returns its exit code. */
  public static int run(String... args) {
    return new CommandLine(new Main()).execute(args);
  }

  public static void main(String[] args) {
    System.exit(run(args));
  }

  static String toolName() {
    return Ccsa.name();
  }
}
