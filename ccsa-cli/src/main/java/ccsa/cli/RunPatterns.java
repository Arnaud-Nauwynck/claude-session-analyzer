package ccsa.cli;

import ccsa.core.extract.FileRule;
import ccsa.core.extract.FileRules;
import ccsa.core.pattern.PatternError;
import ccsa.core.pattern.PatternException;
import ccsa.core.pattern.PatternFile;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.pattern.PatternFileLoader;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads the user's pattern file for one command run: the given file, or else the nearest {@code
 * .ccsa/patterns.yaml} above the current directory. Every problem is printed to stderr, prefixed
 * with the command name, so the user sees why the run stopped.
 */
final class RunPatterns {

  /**
   * The outcome of loading. {@code exitCode} is 0 when {@code patterns} and {@code fileRules} are
   * usable, 1 when the file cannot be read and 2 when it is invalid; {@code patterns} is null in
   * the error cases.
   */
  record Loaded(PatternSet patterns, List<FileRule> fileRules, int exitCode) {

    boolean ok() {
      return exitCode == 0;
    }
  }

  private RunPatterns() {}

  /**
   * Loads and compiles the pattern file for a run over {@code session}. With no file given and none
   * discovered, the result is {@link PatternSet#EMPTY}. The MCP server patterns are generated from
   * the tool names the session actually uses; a run over many sessions passes a null session and
   * gets none, like the server.
   */
  static Loaded load(String command, Path explicitFile, Session session) {
    Path source =
        explicitFile != null
            ? explicitFile.toAbsolutePath()
            : PatternFileLoader.discover(Path.of("")).orElse(null);
    if (source == null) {
      return new Loaded(PatternSet.EMPTY, List.of(), 0);
    }
    PatternFile file;
    try {
      file = PatternFileLoader.read(source);
    } catch (IOException e) {
      System.err.println("ccsa " + command + ": cannot read " + source + ": " + e.getMessage());
      return new Loaded(null, List.of(), 1);
    } catch (PatternFileException e) {
      for (String err : e.errors()) {
        System.err.println("ccsa " + command + ": " + source + ": " + err);
      }
      return new Loaded(null, List.of(), 2);
    }
    List<FileRule> fileRules;
    try {
      fileRules = FileRules.parse(file.fileRules());
    } catch (PatternFileException e) {
      for (String err : e.errors()) {
        System.err.println("ccsa " + command + ": " + source + ": " + err);
      }
      return new Loaded(null, List.of(), 2);
    }
    List<String> toolNames = new ArrayList<>();
    for (ToolCall call : session == null ? List.<ToolCall>of() : ToolCalls.pair(session)) {
      if (call.name() != null) {
        toolNames.add(call.name());
      }
    }
    try {
      return new Loaded(PatternLibrary.compile(file, toolNames), fileRules, 0);
    } catch (PatternException e) {
      for (PatternError err : e.errors()) {
        String where = err.pattern() == null ? "" : " (" + err.pattern() + ")";
        System.err.println("ccsa " + command + ": " + source + where + ": " + err.message());
      }
      return new Loaded(null, List.of(), 2);
    }
  }
}
