package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.NormalizedPath;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.core.shell.ParsedCommand;
import ccsa.core.shell.ParsedCommand.Redirect;
import ccsa.core.shell.ParsedCommand.Stage;
import ccsa.core.shell.ParsedCommand.Statement;
import ccsa.core.shell.ParsedCommand.Token;
import ccsa.core.shell.ShellCommandParser;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * E06: one {@link BashCallRow} per Bash tool call of the session, subagents included. Write targets
 * are heuristic (see {@link BashCallRow}); the command is parsed with {@link ShellCommandParser}.
 */
public final class BashExtractor implements Extractor<BashCallRow> {

  public static final String ID = "E06";

  static final String TOOL = "Bash";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<BashCallRow> rowType() {
    return BashCallRow.class;
  }

  @Override
  public Stream<BashCallRow> extract(Session s, ExtractContext ctx) {
    return ToolCalls.pair(s).stream().filter(c -> TOOL.equals(c.name())).map(c -> row(s, c, ctx));
  }

  private static BashCallRow row(Session s, ToolCall c, ExtractContext ctx) {
    JsonNode in = c.input();
    String command = text(in, "command");
    ToolResultBlock r = c.result();
    String resultText = r == null ? "" : ToolCallExtractor.payloadText(r.content());

    String cwd = c.cwdOr(s.cwd());
    ParsedCommand parsed = command == null ? null : ShellCommandParser.parse(command, cwd);
    List<WriteTarget> targets = parsed == null ? List.of() : writeTargets(parsed);

    Set<String> absolute = new LinkedHashSet<>();
    Set<String> repoRelative = new LinkedHashSet<>();
    for (WriteTarget t : targets) {
      if (s.cwd() == null) {
        continue;
      }
      NormalizedPath np = ctx.normalizePath(t.raw(), cwd, t.cdBase(), s.cwd());
      absolute.add(np.absolute());
      if (np.repoRelative() != null) {
        repoRelative.add(np.repoRelative());
      }
    }

    return new BashCallRow(
        c.toolUseId(),
        s.id(),
        c.agentId(),
        c.entryUuid(),
        c.timestamp(),
        command,
        text(in, "description"),
        r != null && r.isError(),
        c.status(),
        resultText.getBytes(StandardCharsets.UTF_8).length,
        c.latency() == null ? null : c.latency().toMillis(),
        in != null && in.path("run_in_background").asBoolean(false),
        List.copyOf(absolute),
        List.copyOf(repoRelative),
        parsed == null ? null : firstProgram(parsed));
  }

  /** A write target as written, with the cd base of its stage when known. */
  record WriteTarget(String raw, String cdBase) {}

  /**
   * The write targets of a parsed command line, in order: for each stage, its redirections, then
   * the destinations of {@code sed -i}, {@code tee}, {@code mv}, {@code cp} and {@code rm}. Nested
   * {@code bash -c} scripts and subshells are included.
   */
  static List<WriteTarget> writeTargets(ParsedCommand parsed) {
    List<WriteTarget> out = new ArrayList<>();
    collect(parsed.statements(), out);
    return out;
  }

  private static void collect(List<Statement> statements, List<WriteTarget> out) {
    for (Statement st : statements) {
      for (Stage stage : st.pipeline()) {
        for (Redirect rd : stage.redirects()) {
          if (isFileWrite(rd)) {
            out.add(new WriteTarget(rd.target().text(), stage.cwd()));
          }
        }
        for (String arg : commandTargets(stage)) {
          out.add(new WriteTarget(arg, stage.cwd()));
        }
        if (stage.nested() != null) {
          collect(stage.nested().statements(), out);
        }
        collect(stage.subshell(), out);
      }
    }
  }

  /** An output redirection to a real file: not an fd duplication, not /dev/null. */
  static boolean isFileWrite(Redirect rd) {
    if (rd.target() == null || rd.op() == null || rd.op().contains("<")) {
      return false;
    }
    if (!rd.op().contains(">")) {
      return false;
    }
    String t = rd.target().text();
    return t != null && !t.isEmpty() && !t.matches("\\d+|-") && !t.equals("/dev/null");
  }

  /** The destinations written by the command word of a stage, by command name. */
  static List<String> commandTargets(Stage stage) {
    List<Token> cmd = stage.command();
    if (cmd.isEmpty()) {
      return List.of();
    }
    List<Token> args = cmd.subList(1, cmd.size());
    List<String> positional = new ArrayList<>();
    for (Token t : args) {
      String v = t.text();
      if (!v.startsWith("-") || v.equals("-") || t.quoted()) {
        positional.add(v);
      }
    }
    return switch (program(cmd.get(0).text())) {
      case "sed" -> {
        SedArgs sed = sedArgs(args.stream().map(Token::text).toList());
        yield sed.inPlace() ? sed.files() : List.of();
      }
      case "tee", "rm" -> positional;
      case "mv", "cp" ->
          positional.size() >= 2 ? List.of(positional.get(positional.size() - 1)) : List.of();
      default -> List.of();
    };
  }

  /** What the arguments of a {@code sed} command say: whether it edits, and which files. */
  record SedArgs(boolean inPlace, List<String> files) {}

  /**
   * The files of a {@code sed} command are its words after the script; when {@code -e} or {@code
   * -f} gives the script, every word is a file.
   */
  static SedArgs sedArgs(List<String> args) {
    boolean inPlace = false;
    boolean scriptGiven = false;
    List<String> words = new ArrayList<>();
    for (int i = 0; i < args.size(); i++) {
      String a = args.get(i);
      if (a.equals("--")) {
        words.addAll(args.subList(i + 1, args.size()));
        break;
      }
      if (a.startsWith("--")) {
        inPlace |= a.startsWith("--in-place");
        scriptGiven |= a.startsWith("--expression") || a.startsWith("--file");
        if (a.equals("--expression") || a.equals("--file")) {
          i++;
        }
      } else if (a.length() > 1 && a.startsWith("-")) {
        // a cluster such as -ne; what follows i, e, f or l in it belongs to that option
        for (int k = 1; k < a.length(); k++) {
          char o = a.charAt(k);
          if (o == 'i') {
            inPlace = true;
            break;
          }
          if (o == 'e' || o == 'f' || o == 'l') {
            scriptGiven |= o != 'l';
            if (k == a.length() - 1) {
              i++;
            }
            break;
          }
        }
      } else if (!a.isEmpty()) {
        words.add(a);
      }
    }
    if (!scriptGiven && !words.isEmpty()) {
      words.remove(0);
    }
    return new SedArgs(inPlace, words);
  }

  /** The width of {@code bash_cmd.first_program}; a file name is at most 255 bytes anyway. */
  private static final int FIRST_PROGRAM_MAX = 256;

  /**
   * The first word of the first stage, without its directory: {@code /usr/bin/git} is git. Null
   * when what remains is too long to be a program name, as when the word is a quoted script.
   */
  static String firstProgram(ParsedCommand parsed) {
    if (parsed.statements().isEmpty()) {
      return null;
    }
    List<Stage> pipeline = parsed.statements().get(0).pipeline();
    if (pipeline.isEmpty() || pipeline.get(0).argv().isEmpty()) {
      return null;
    }
    String program = program(pipeline.get(0).argv().get(0).text());
    return program.length() > FIRST_PROGRAM_MAX ? null : program;
  }

  /** The program name: the part after the last slash. */
  static String program(String word) {
    int slash = word.lastIndexOf('/');
    return slash < 0 ? word : word.substring(slash + 1);
  }

  private static String text(JsonNode in, String field) {
    if (in == null) {
      return null;
    }
    JsonNode v = in.get(field);
    return v != null && v.isTextual() ? v.asText() : null;
  }
}
