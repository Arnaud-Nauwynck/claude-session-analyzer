package ccsa.server;

import ccsa.cli.Main;

/**
 * Entry point of {@code ccsa.jar}. With no arguments, or with server options such as {@code
 * --server.port=8080}, it starts the {@link Server}. Otherwise the arguments go to the {@code ccsa}
 * command line ({@code java -jar ccsa.jar index}).
 */
public final class Launcher {

  /** Logback set-up of the command line: warnings and errors only, on stderr. */
  static final String CLI_LOGBACK = "ccsa-cli-logback.xml";

  private Launcher() {}

  public static void main(String[] args) {
    if (!isCommandLine(args)) {
      Server.main(args);
      return;
    }
    // Without Spring Boot, logback would print every debug message of the libraries on stdout.
    // This must be set before the first logger is created.
    if (System.getProperty("logback.configurationFile") == null) {
      System.setProperty("logback.configurationFile", CLI_LOGBACK);
    }
    System.exit(Main.run(args));
  }

  /**
   * Whether the arguments are for the command line: the first one is a subcommand (or a mistyped
   * one, which the command line reports), or asks for help or the version. Server options all start
   * with {@code --}.
   */
  static boolean isCommandLine(String[] args) {
    if (args.length == 0) {
      return false;
    }
    String first = args[0];
    return !first.startsWith("--") || first.equals("--help") || first.equals("--version");
  }
}
