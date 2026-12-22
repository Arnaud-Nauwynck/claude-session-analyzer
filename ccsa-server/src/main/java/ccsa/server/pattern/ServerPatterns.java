package ccsa.server.pattern;

import ccsa.core.extract.FileRule;
import ccsa.core.extract.FileRules;
import ccsa.core.pattern.PatternError;
import ccsa.core.pattern.PatternException;
import ccsa.core.pattern.PatternFile;
import ccsa.core.pattern.PatternFileException;
import ccsa.core.pattern.PatternFileLoader;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.PatternSet;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The user's pattern file as the server loaded it at startup. As in the CLI, no patterns are in
 * effect when there is no file.
 */
public final class ServerPatterns {

  private final Path source;
  private final PatternFile file;
  private final PatternSet patterns;
  private final List<FileRule> fileRules;

  private ServerPatterns(
      Path source, PatternFile file, PatternSet patterns, List<FileRule> fileRules) {
    this.source = source;
    this.file = file;
    this.patterns = patterns;
    this.fileRules = fileRules;
  }

  /**
   * Loads and compiles {@code explicitFile}, or when it is null the nearest {@code
   * .ccsa/patterns.yaml} at or above {@code start}.
   *
   * @throws PatternStartupException with every problem when the file cannot be read or is invalid
   */
  static ServerPatterns load(Path explicitFile, Path start) {
    Path source =
        explicitFile != null
            ? explicitFile.toAbsolutePath()
            : PatternFileLoader.discover(start).orElse(null);
    if (source == null) {
      return new ServerPatterns(null, null, PatternSet.EMPTY, List.of());
    }
    try {
      PatternFile file = PatternFileLoader.read(source);
      PatternSet patterns = PatternLibrary.compile(file);
      List<FileRule> fileRules = FileRules.parse(file.fileRules());
      return new ServerPatterns(source, file, patterns, fileRules);
    } catch (IOException e) {
      throw new PatternStartupException(source, List.of("cannot read the file: " + e), e);
    } catch (PatternFileException e) {
      throw new PatternStartupException(source, e.errors(), e);
    } catch (PatternException e) {
      List<String> errors = new ArrayList<>();
      for (PatternError err : e.errors()) {
        errors.add((err.pattern() == null ? "" : err.pattern() + ": ") + err.message());
      }
      throw new PatternStartupException(source, errors, e);
    }
  }

  /** The file the patterns came from; empty when there is none. */
  public Optional<Path> source() {
    return Optional.ofNullable(source);
  }

  /** The compiled patterns, without the ones generated per MCP server. */
  public PatternSet patterns() {
    return patterns;
  }

  /** The user file-access rules (E18) of the file, parsed; empty when there is no file. */
  public List<FileRule> fileRules() {
    return fileRules;
  }

  /** The compiled patterns plus one per MCP server seen in {@code toolNames}, as the CLI uses. */
  public PatternSet patternsFor(Collection<String> toolNames) {
    return file == null ? patterns : PatternLibrary.compile(file, toolNames);
  }
}
