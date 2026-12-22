package ccsa.cli;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.Extractor;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.schema.RowCsv;
import ccsa.core.schema.RowJson;
import ccsa.core.schema.RowSchema;
import ccsa.core.session.Session;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code ccsa extract}: prints the rows of one extract for one session, or lists the extracts.
 *
 * <p>Exit codes: 0 success; 1 a file could not be read; 2 usage error or ambiguous session prefix;
 * 3 no session matches.
 */
@Command(
    name = "extract",
    mixinStandardHelpOptions = true,
    description =
        "Print the rows of one extract (E01..E18) for a session, or list the extracts."
            + " Exit codes: 0 ok, 1 read failure, 2 usage error or ambiguous session, 3 no session.")
final class ExtractCommand implements Callable<Integer> {

  @Parameters(index = "0", arity = "0..1", paramLabel = "EXTRACT", description = "e.g. E04")
  String extractId;

  @Parameters(index = "1", arity = "0..1", paramLabel = "SESSION", description = "id or prefix")
  String session;

  @Option(names = "--list", description = "List the registered extracts and exit")
  boolean list;

  @Option(names = "--format", defaultValue = "json", description = "json (default) or csv")
  String format;

  @Option(
      names = "--config-dir",
      paramLabel = "DIR",
      description = "Claude config directory (default: $CLAUDE_CONFIG_DIR, else ~/.claude)")
  Path configDir;

  @Option(names = "--include-subagents", description = "Keep subagent rows (the default)")
  boolean includeSubagents;

  @Option(names = "--no-subagents", description = "Leave out the rows of subagents")
  boolean noSubagents;

  @Option(
      names = "--patterns",
      paramLabel = "FILE",
      description =
          "Pattern file (default: the nearest .ccsa/patterns.yaml above the current directory)")
  Path patternsFile;

  @Override
  public Integer call() {
    ExtractorRegistry registry = ExtractorRegistry.load();
    if (list) {
      for (Extractor<?> e : registry.all()) {
        System.out.println(e.id() + " " + e.rowType().getSimpleName());
      }
      return 0;
    }
    if (extractId == null || session == null) {
      System.err.println("ccsa extract: EXTRACT and SESSION are required (or use --list)");
      return 2;
    }
    if (!format.equals("json") && !format.equals("csv")) {
      System.err.println("ccsa extract: --format must be json or csv");
      return 2;
    }
    Extractor<?> extractor = registry.byId(extractId).orElse(null);
    if (extractor == null) {
      System.err.println("ccsa extract: unknown extract " + extractId + " (see --list)");
      return 2;
    }
    Path dir = (configDir != null ? configDir : DriftCommand.defaultConfigDir()).toAbsolutePath();
    try {
      SessionLocator.Located located = SessionLocator.find(dir, session);
      Session s = SessionLocator.load(located);
      RunPatterns.Loaded patterns = RunPatterns.load("extract", patternsFile, s);
      if (!patterns.ok()) {
        return patterns.exitCode();
      }
      ExtractContext ctx =
          CliContext.forConfigDir(dir)
              .withPatterns(patterns.patterns())
              .withFileRules(patterns.fileRules());
      RowSchema schema = RowSchema.of(extractor.rowType());
      List<? extends Record> rows = rows(extractor, s, ctx, !noSubagents);
      System.out.print(
          format.equals("csv")
              ? RowCsv.render(schema, rows)
              : rows.stream()
                  .map(row -> RowJson.toJson(row) + "\n")
                  .collect(Collectors.joining()));
      return 0;
    } catch (SessionLocator.LookupException e) {
      System.err.println("ccsa extract: " + e.getMessage());
      return e.exitCode();
    } catch (IOException e) {
      System.err.println("ccsa extract: " + e.getMessage());
      return 1;
    }
  }

  /** The rows of one extract, without subagent rows when {@code withSubagents} is false. */
  static <R extends Record> List<R> rows(
      Extractor<R> extractor, Session s, ExtractContext ctx, boolean withSubagents) {
    return extractor
        .extract(s, ctx)
        .filter(r -> withSubagents || !isSubagentRow(r))
        .toList();
  }

  /** True when the row carries an {@code agentId} (subagent rows do, main-agent rows do not). */
  static boolean isSubagentRow(Record row) {
    JsonNode agent = RowJson.toNode(row).get("agentId");
    return agent != null && !agent.isNull();
  }
}
