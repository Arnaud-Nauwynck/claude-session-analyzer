package ccsa.cli;

import ccsa.core.pattern.MatchMode;
import ccsa.core.pattern.PatternCompiler;
import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternError;
import ccsa.core.pattern.PatternException;
import ccsa.core.pattern.PatternFile;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.pattern.PatternFileLoader;
import ccsa.core.pattern.PatternId;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.pattern.Syntax;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code ccsa patterns}: work with tool-call patterns. Only {@code test} exists so far. */
@Command(
    name = "patterns",
    mixinStandardHelpOptions = true,
    description = "Work with tool-call patterns.",
    subcommands = {PatternsCommand.TestCommand.class})
final class PatternsCommand implements Callable<Integer> {

  @Override
  public Integer call() {
    CommandLine.usage(this, System.out);
    return 0;
  }

  /**
   * {@code ccsa patterns test PATTERN}: counts the tool calls that match a pattern and prints a
   * sample. Exit codes: 0 ok; 1 a file could not be read; 2 usage error, invalid pattern or
   * ambiguous session; 3 no session matches.
   */
  @Command(
      name = "test",
      mixinStandardHelpOptions = true,
      description =
          "Count the tool calls matching a pattern, with a share and sample rows."
              + " Exit codes: 0 ok, 1 read failure, 2 usage or pattern error, 3 no session.")
  static final class TestCommand implements Callable<Integer> {

    static final int SAMPLE_INPUT_MAX = 160;

    @Parameters(index = "0", paramLabel = "PATTERN", description = "e.g. 'Bash(mvn*test*)'")
    String pattern;

    @Option(
        names = "--syntax",
        defaultValue = "rule",
        description = "rule (default), glob, regex or jsonpath")
    String syntax;

    @Option(names = "--tool", defaultValue = "*", description = "Tool name glob (default *)")
    String tool;

    @Option(names = "--limit", defaultValue = "50", description = "Sample rows to print")
    int limit;

    @Option(names = "--session", paramLabel = "ID", description = "One session id or prefix")
    String session;

    @Option(names = "--project", paramLabel = "X", description = "One encoded project directory")
    String project;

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
      Syntax parsed;
      try {
        parsed = Syntax.valueOf(syntax.toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
        System.err.println("ccsa patterns test: --syntax must be rule, glob, regex or jsonpath");
        return 2;
      }
      int fileStatus = checkPatternFile();
      if (fileStatus != 0) {
        return fileStatus;
      }
      PatternSet set;
      try {
        set =
            PatternCompiler.compile(
                List.of(PatternDef.of("test", parsed, pattern)), MatchMode.FIRST);
      } catch (PatternException e) {
        for (PatternError err : e.errors()) {
          System.err.println("ccsa patterns test: " + err.message());
        }
        return 2;
      }
      Path dir = (configDir != null ? configDir : DriftCommand.defaultConfigDir()).toAbsolutePath();
      try {
        List<SessionLocator.Located> targets = targets(dir);
        Pattern toolGlob = glob(tool);
        long total = 0;
        long matched = 0;
        List<String> samples = new java.util.ArrayList<>();
        for (SessionLocator.Located l : targets) {
          Session s = SessionLocator.load(l);
          for (ToolCall call : ToolCalls.pair(s)) {
            if (call.name() == null || !toolGlob.matcher(call.name()).matches()) {
              continue;
            }
            total++;
            if (isMatch(set.match(call))) {
              matched++;
              if (samples.size() < limit) {
                samples.add(sample(s.id(), call));
              }
            }
          }
        }
        StringBuilder out = new StringBuilder();
        out.append("pattern: ").append(pattern).append(" (syntax ").append(parsed).append(")\n");
        out.append("tool: ").append(tool).append('\n');
        out.append("sessions: ").append(targets.size()).append('\n');
        out.append("matches: ").append(matched).append(" of ").append(total).append(" calls");
        out.append(
            String.format(Locale.ROOT, " (%.1f%%)", total == 0 ? 0.0 : 100.0 * matched / total));
        out.append('\n');
        out.append("sample (").append(samples.size()).append(" of ").append(matched).append("):\n");
        samples.forEach(line -> out.append("  ").append(line).append('\n'));
        System.out.print(out);
        return 0;
      } catch (SessionLocator.LookupException e) {
        System.err.println("ccsa patterns test: " + e.getMessage());
        return e.exitCode();
      } catch (IOException e) {
        System.err.println("ccsa patterns test: " + e.getMessage());
        return 1;
      }
    }

    /**
     * Reads the pattern file, given or discovered, and checks that its patterns compile. Prints
     * every problem to stderr. Returns 0 when the file is fine or absent, 1 when it cannot be read,
     * and 2 when it is invalid.
     */
    private int checkPatternFile() {
      Path source;
      if (patternsFile != null) {
        source = patternsFile.toAbsolutePath();
      } else {
        source = PatternFileLoader.discover(Path.of("")).orElse(null);
        if (source == null) {
          return 0;
        }
      }
      PatternFile file;
      try {
        file = PatternFileLoader.read(source);
      } catch (IOException e) {
        System.err.println("ccsa patterns test: cannot read " + source + ": " + e.getMessage());
        return 1;
      } catch (PatternFileException e) {
        for (String err : e.errors()) {
          System.err.println("ccsa patterns test: " + source + ": " + err);
        }
        return 2;
      }
      try {
        PatternLibrary.compile(file);
      } catch (PatternException e) {
        for (PatternError err : e.errors()) {
          String where = err.pattern() == null ? "" : " (" + err.pattern() + ")";
          System.err.println("ccsa patterns test: " + source + where + ": " + err.message());
        }
        return 2;
      }
      return 0;
    }

    private List<SessionLocator.Located> targets(Path dir)
        throws IOException, SessionLocator.LookupException {
      if (session != null) {
        return List.of(SessionLocator.find(dir, session));
      }
      return SessionLocator.list(dir, project);
    }

    /** The pattern set answers with the unclassified id when nothing matches. */
    static boolean isMatch(List<PatternId> ids) {
      return !ids.isEmpty() && !ids.get(0).equals(PatternId.UNCLASSIFIED);
    }

    static String sample(String sessionId, ToolCall call) {
      String input = call.input() == null ? "" : call.input().toString();
      String oneLine = input.replaceAll("\\s+", " ");
      if (oneLine.length() > SAMPLE_INPUT_MAX) {
        oneLine = oneLine.substring(0, SAMPLE_INPUT_MAX) + "…";
      }
      return sessionId
          + " "
          + call.name()
          + " "
          + call.status()
          + " "
          + call.toolUseId()
          + " "
          + oneLine;
    }

    /** A tool-name glob: {@code *} matches any run of characters, {@code ?} one character. */
    static Pattern glob(String glob) {
      StringBuilder re = new StringBuilder();
      for (char c : glob.toCharArray()) {
        switch (c) {
          case '*' -> re.append(".*");
          case '?' -> re.append('.');
          default -> re.append(Pattern.quote(String.valueOf(c)));
        }
      }
      return Pattern.compile(re.toString());
    }
  }
}
