package ccsa.core.shell;

import ccsa.core.shell.ParsedCommand.Redirect;
import ccsa.core.shell.ParsedCommand.Stage;
import ccsa.core.shell.ParsedCommand.Statement;
import ccsa.core.shell.ParsedCommand.Token;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Deterministic parser for the shell command strings of Bash tool calls. It does not run or expand
 * anything. It splits a command into statements, pipelines and stages, removes quotes, captures
 * redirections and heredoc bodies, tracks the working directory through {@code cd}, {@code pushd}
 * and {@code popd}, and unwraps common wrappers ({@code sudo}, {@code env}, {@code time}, {@code
 * nice}, {@code timeout}, {@code xargs}, {@code bash -c}).
 *
 * <p>Not modelled: reserved words such as {@code if} or {@code for} (they are plain words), brace
 * expansion, and arithmetic. Parsing never throws; problems are reported in the result.
 */
public final class ShellCommandParser {

  private static final int MAX_NESTING = 8;
  private static final Set<String> SHELLS = Set.of("bash", "sh", "zsh", "dash", "ksh");

  private final String s;
  private final int n;
  private final int depth;
  private final List<String> errors = new ArrayList<>();
  private int pos;
  private String cwd;

  /** Dir stack for pushd/popd; null entries mean an unknown directory. */
  private final List<String> dirStack = new ArrayList<>();

  /** Newline that ends the line holding a heredoc operator, or -1; body continues after it. */
  private int heredocLineEnd = -1;

  /** Position where parsing resumes after that newline (past the heredoc bodies). */
  private int heredocBodyEnd = -1;

  /** Set by readDoubleQuoted when a $ or backtick was seen. */
  private boolean expansionSeen;

  private ShellCommandParser(String command, String cwd, int depth) {
    this.s = command;
    this.n = command.length();
    this.cwd = cwd;
    this.depth = depth;
  }

  /**
   * Parses one command string.
   *
   * @param command the command as given to the shell (may be null, treated as empty)
   * @param cwd the working directory at the start, or null if unknown
   */
  public static ParsedCommand parse(String command, String cwd) {
    return parse(command, cwd, 0);
  }

  private static ParsedCommand parse(String command, String cwd, int depth) {
    if (depth > MAX_NESTING) {
      return new ParsedCommand(List.of(), List.of("nesting too deep"));
    }
    ShellCommandParser p = new ShellCommandParser(command == null ? "" : command, cwd, depth);
    try {
      List<Statement> statements = p.parseList(false);
      return new ParsedCommand(statements, p.errors);
    } catch (RuntimeException e) {
      p.errors.add("internal error: " + e);
      return new ParsedCommand(List.of(), p.errors);
    }
  }

  // ---- command lists -------------------------------------------------------------------------

  private List<Statement> parseList(boolean inSubshell) {
    List<Statement> out = new ArrayList<>();
    while (true) {
      skipBlanks();
      if (pos >= n) {
        break;
      }
      char c = s.charAt(pos);
      if (c == '\n') {
        consumeNewline();
        continue;
      }
      if (c == ';') {
        pos++;
        continue;
      }
      if (c == ')') {
        if (inSubshell) {
          break;
        }
        error("unexpected ')' at offset " + pos);
        pos++;
        continue;
      }
      if (c == '&' && !s.startsWith("&>", pos)) {
        if (s.startsWith("&&", pos)) {
          error("missing command before && at offset " + pos);
          pos += 2;
        } else {
          pos++;
        }
        continue;
      }
      if (c == '|') {
        error("missing command before | at offset " + pos);
        pos += s.startsWith("||", pos) ? 2 : 1;
        continue;
      }
      int before = pos;
      String pre = cwd;
      List<Stage> pipeline = parsePipeline(pre);
      skipBlanks();
      String op = peekListOperator();
      if (op == null) {
        if (!pipeline.isEmpty()) {
          out.add(new Statement(pipeline, null));
        }
        break;
      }
      if (op.equals(")")) {
        if (!pipeline.isEmpty()) {
          out.add(new Statement(pipeline, null));
        }
        if (inSubshell) {
          break;
        }
        continue;
      }
      String joiner;
      switch (op) {
        case "\n" -> {
          consumeNewline();
          joiner = "\n";
        }
        case "&&", "||" -> {
          pos += 2;
          joiner = op;
        }
        case ";" -> {
          pos++;
          joiner = ";";
        }
        case "&" -> {
          pos++;
          joiner = "&";
          // A background list runs in a subshell: its cd does not leak out.
          cwd = pre;
        }
        default -> {
          error("unexpected character at offset " + pos);
          pos++;
          joiner = ";";
        }
      }
      if (!pipeline.isEmpty()) {
        out.add(new Statement(pipeline, joiner));
      }
      if (pos == before) {
        pos++;
      }
    }
    return out;
  }

  /** Returns the list operator at {@code pos} without consuming it, or null at end of input. */
  private String peekListOperator() {
    if (pos >= n) {
      return null;
    }
    char c = s.charAt(pos);
    if (c == '\n') return "\n";
    if (c == ';') return ";";
    if (c == ')') return ")";
    if (s.startsWith("&&", pos)) return "&&";
    if (s.startsWith("||", pos)) return "||";
    if (c == '&') return "&";
    return "?";
  }

  // ---- pipelines and stages ------------------------------------------------------------------

  private List<Stage> parsePipeline(String pre) {
    List<Stage> stages = new ArrayList<>();
    while (true) {
      Stage st = parseStage();
      String pipeOp = null;
      skipBlanks();
      if (s.startsWith("|&", pos)) {
        pipeOp = "|&";
        pos += 2;
      } else if (pos < n && s.charAt(pos) == '|' && !s.startsWith("||", pos)) {
        pipeOp = "|";
        pos++;
      }
      stages.add(withPipe(st, pipeOp));
      if (pipeOp == null) {
        break;
      }
      // Each stage of a pipeline runs in a subshell: a cd in one stage does not reach the next.
      cwd = pre;
    }
    if (stages.size() > 1) {
      cwd = pre;
    }
    return stages;
  }

  private Stage parseStage() {
    String stageCwd = cwd;
    List<String> env = new ArrayList<>();
    List<Token> argv = new ArrayList<>();
    List<Redirect> redirects = new ArrayList<>();
    List<Statement> subshell = new ArrayList<>();
    boolean isSubshell = false;
    while (true) {
      skipBlanks();
      if (pos >= n) {
        break;
      }
      char c = s.charAt(pos);
      if (c == '\n' || c == ';' || c == '|' || c == ')') {
        break;
      }
      if (c == '&') {
        if (s.startsWith("&>", pos)) {
          redirects.add(parseRedirect(null));
          continue;
        }
        break;
      }
      if (c == '(') {
        String saved = cwd;
        pos++;
        subshell.addAll(parseList(true));
        skipBlanks();
        if (pos < n && s.charAt(pos) == ')') {
          pos++;
        } else {
          error("unclosed '(' for subshell");
        }
        cwd = saved;
        isSubshell = true;
        break;
      }
      if (c == '<' || c == '>') {
        redirects.add(parseRedirect(null));
        continue;
      }
      if (Character.isDigit(c)) {
        int j = pos;
        while (j < n && Character.isDigit(s.charAt(j))) {
          j++;
        }
        if (j < n && (s.charAt(j) == '<' || s.charAt(j) == '>')) {
          String fd = s.substring(pos, j);
          pos = j;
          redirects.add(parseRedirect(fd));
          continue;
        }
      }
      int wordStart = pos;
      Token w = parseWord();
      if (pos == wordStart) {
        error("unexpected character at offset " + pos);
        pos++;
        continue;
      }
      String raw = s.substring(wordStart, pos);
      if (argv.isEmpty() && raw.matches("[A-Za-z_][A-Za-z0-9_]*=.*")) {
        env.add(w.text());
      } else {
        argv.add(w);
      }
    }
    if (isSubshell && argv.isEmpty()) {
      return new Stage(stageCwd, env, argv, List.of(), redirects, null, subshell, null);
    }
    Unwrapped u = unwrap(argv, env, stageCwd);
    applyDirectoryChange(argv);
    return new Stage(stageCwd, env, argv, u.command(), redirects, null, subshell, u.nested());
  }

  private static Stage withPipe(Stage st, String pipeOp) {
    return new Stage(
        st.cwd(),
        st.env(),
        st.argv(),
        st.command(),
        st.redirects(),
        pipeOp,
        st.subshell(),
        st.nested());
  }

  // ---- redirections and heredocs -------------------------------------------------------------

  /**
   * Parses a redirection at {@code pos}; {@code fd} is a digit prefix already consumed, or null.
   */
  private Redirect parseRedirect(String fd) {
    String op;
    if (s.startsWith("&>>", pos)) {
      op = "&>>";
    } else if (s.startsWith("&>", pos)) {
      op = "&>";
    } else if (s.startsWith(">>", pos)) {
      op = ">>";
    } else if (s.startsWith(">&", pos)) {
      op = ">&";
    } else if (s.charAt(pos) == '>') {
      op = ">";
    } else if (s.startsWith("<<<", pos)) {
      op = "<<<";
    } else if (s.startsWith("<<-", pos)) {
      op = "<<-";
    } else if (s.startsWith("<<", pos)) {
      op = "<<";
    } else if (s.startsWith("<&", pos)) {
      op = "<&";
    } else {
      op = "<";
    }
    pos += op.length();
    skipSpaces();
    if (op.equals("<<") || op.equals("<<-")) {
      Token delim = parseWord();
      if (delim.text().isEmpty()) {
        error("missing heredoc delimiter");
      }
      String body = readHeredoc(delim.text(), op.equals("<<-"));
      return new Redirect((fd == null ? "" : fd) + op, delim, body);
    }
    if (pos >= n || isMeta(s.charAt(pos))) {
      error("missing redirection target at offset " + pos);
      return new Redirect((fd == null ? "" : fd) + op, null, null);
    }
    Token target = parseWord();
    if (op.equals(">&") && target.text().matches("[0-9]+") && !target.quoted()) {
      return new Redirect((fd == null ? "1" : fd) + ">&" + target.text(), null, null);
    }
    return new Redirect((fd == null ? "" : fd) + op, target, null);
  }

  /**
   * Reads a heredoc body that starts on the line after the current one. The body is removed from
   * the command stream: parsing resumes after it at the next newline.
   */
  private String readHeredoc(String delim, boolean stripTabs) {
    int lineEnd = heredocLineEnd >= 0 ? heredocLineEnd : s.indexOf('\n', pos);
    if (lineEnd < 0) {
      error("unterminated heredoc '" + delim + "'");
      heredocLineEnd = n;
      heredocBodyEnd = n;
      return "";
    }
    int p = heredocLineEnd >= 0 ? heredocBodyEnd : lineEnd + 1;
    StringBuilder body = new StringBuilder();
    boolean found = false;
    while (p < n) {
      int nl = s.indexOf('\n', p);
      int end = nl < 0 ? n : nl;
      String line = s.substring(p, end);
      int next = nl < 0 ? n : nl + 1;
      String cmp = stripTabs ? line.replaceFirst("^\t+", "") : line;
      if (cmp.equals(delim)) {
        found = true;
        p = next;
        break;
      }
      body.append(line).append('\n');
      p = next;
    }
    if (!found) {
      error("unterminated heredoc '" + delim + "'");
    }
    heredocLineEnd = lineEnd;
    heredocBodyEnd = p;
    return body.toString();
  }

  private void consumeNewline() {
    if (heredocLineEnd >= 0 && pos == heredocLineEnd) {
      pos = heredocBodyEnd;
      heredocLineEnd = -1;
      heredocBodyEnd = -1;
    } else {
      pos++;
    }
  }

  // ---- words ---------------------------------------------------------------------------------

  /** Reads one word at {@code pos} with quote removal. Returns an empty token if none. */
  private Token parseWord() {
    StringBuilder sb = new StringBuilder();
    boolean quoted = false;
    boolean exp = false;
    boolean glob = false;
    expansionSeen = false;
    while (pos < n) {
      char c = s.charAt(pos);
      if (isMeta(c)) {
        break;
      }
      switch (c) {
        case '\\' -> {
          quoted = true;
          if (pos + 1 < n) {
            if (s.charAt(pos + 1) != '\n') {
              sb.append(s.charAt(pos + 1));
            }
            pos += 2;
          } else {
            pos++;
          }
        }
        case '\'' -> {
          quoted = true;
          int close = s.indexOf('\'', pos + 1);
          if (close < 0) {
            error("unterminated single quote at offset " + pos);
            sb.append(s.substring(pos + 1));
            pos = n;
          } else {
            sb.append(s, pos + 1, close);
            pos = close + 1;
          }
        }
        case '"' -> {
          quoted = true;
          pos = readDoubleQuoted(sb, pos);
          exp |= expansionSeen;
        }
        case '$' -> {
          if (pos + 1 < n && s.charAt(pos + 1) == '\'') {
            quoted = true;
            pos = readAnsiQuoted(sb, pos);
          } else if (pos + 1 < n && s.charAt(pos + 1) == '(') {
            exp = true;
            pos = readBalanced(sb, pos);
          } else {
            exp = true;
            sb.append('$');
            pos++;
          }
        }
        case '`' -> {
          exp = true;
          pos = readBacktick(sb, pos);
        }
        case '*', '?', '[' -> {
          glob = true;
          sb.append(c);
          pos++;
        }
        default -> {
          sb.append(c);
          pos++;
        }
      }
    }
    return new Token(sb.toString(), quoted, exp, glob);
  }

  /** Reads a double-quoted string starting at {@code start}; returns the index after it. */
  private int readDoubleQuoted(StringBuilder sb, int start) {
    int p = start + 1;
    while (p < n) {
      char c = s.charAt(p);
      if (c == '"') {
        return p + 1;
      }
      if (c == '\\' && p + 1 < n && "\"\\$`\n".indexOf(s.charAt(p + 1)) >= 0) {
        if (s.charAt(p + 1) != '\n') {
          sb.append(s.charAt(p + 1));
        }
        p += 2;
        continue;
      }
      if (c == '$' && p + 1 < n && s.charAt(p + 1) == '(') {
        expansionSeen = true;
        p = readBalanced(sb, p);
        continue;
      }
      if (c == '$' || c == '`') {
        expansionSeen = true;
      }
      if (c == '`') {
        p = readBacktick(sb, p);
        continue;
      }
      sb.append(c);
      p++;
    }
    error("unterminated double quote at offset " + start);
    return n;
  }

  /** Reads {@code $'...'} with the common escapes; {@code start} is the index of the {@code $}. */
  private int readAnsiQuoted(StringBuilder sb, int start) {
    int p = start + 2;
    while (p < n) {
      char c = s.charAt(p);
      if (c == '\'') {
        return p + 1;
      }
      if (c == '\\' && p + 1 < n) {
        char e = s.charAt(p + 1);
        sb.append(
            switch (e) {
              case 'n' -> '\n';
              case 't' -> '\t';
              case 'r' -> '\r';
              default -> e;
            });
        p += 2;
        continue;
      }
      sb.append(c);
      p++;
    }
    error("unterminated $' quote at offset " + start);
    return n;
  }

  /** Copies {@code $(...)} verbatim, balancing parentheses; {@code start} is the index of the $. */
  private int readBalanced(StringBuilder sb, int start) {
    int depth = 0;
    int p = start + 1;
    while (p < n) {
      char c = s.charAt(p);
      if (c == '\'') {
        int close = s.indexOf('\'', p + 1);
        p = close < 0 ? n : close + 1;
        continue;
      }
      if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0) {
          sb.append(s, start, p + 1);
          return p + 1;
        }
      }
      p++;
    }
    error("unterminated $( at offset " + start);
    sb.append(s, start, n);
    return n;
  }

  /**
   * Copies a backtick command substitution verbatim; {@code start} is the index of the backtick.
   */
  private int readBacktick(StringBuilder sb, int start) {
    int close = s.indexOf('`', start + 1);
    if (close < 0) {
      error("unterminated backtick at offset " + start);
      sb.append(s, start, n);
      return n;
    }
    sb.append(s, start, close + 1);
    return close + 1;
  }

  // ---- working directory ---------------------------------------------------------------------

  /** Updates {@link #cwd} for cd, pushd and popd. Other commands leave it alone. */
  private void applyDirectoryChange(List<Token> argv) {
    if (argv.isEmpty()) {
      return;
    }
    switch (argv.get(0).text()) {
      case "cd" -> cwd = cdTarget(argv, cwd);
      case "pushd" -> {
        dirStack.add(cwd);
        cwd = cdTarget(argv, cwd);
      }
      case "popd" -> {
        cwd = dirStack.isEmpty() ? null : dirStack.remove(dirStack.size() - 1);
      }
      default -> {}
    }
  }

  private static String cdTarget(List<Token> argv, String current) {
    Token target = null;
    for (int i = 1; i < argv.size(); i++) {
      String t = argv.get(i).text();
      if (t.equals("-")) {
        return null; // previous directory: not known statically
      }
      if (t.startsWith("-") && t.length() > 1) {
        continue; // -L, -P, -e and the like
      }
      target = argv.get(i);
      break;
    }
    if (target == null) {
      return "~";
    }
    if (target.hasExpansion()) {
      return null;
    }
    return join(current, target.text());
  }

  /** Lexically joins {@code rel} onto {@code base}; null when the base is unknown. */
  static String join(String base, String rel) {
    if (rel.startsWith("/") || rel.startsWith("~")) {
      return normalize(rel);
    }
    if (base == null) {
      return null;
    }
    return normalize(base + "/" + rel);
  }

  /** Resolves {@code .} and {@code ..}; a leading {@code ~} or {@code /} is kept. */
  static String normalize(String path) {
    boolean abs = path.startsWith("/");
    boolean tilde = path.startsWith("~");
    List<String> stack = new ArrayList<>();
    int fixed = 0;
    for (String seg : path.split("/")) {
      if (seg.isEmpty() || seg.equals(".")) {
        continue;
      }
      if (seg.equals("..")) {
        if (stack.size() > fixed) {
          stack.remove(stack.size() - 1);
        }
      } else {
        stack.add(seg);
        if (tilde && stack.size() == 1) {
          fixed = 1;
        }
      }
    }
    String body = String.join("/", stack);
    if (tilde) {
      return body.isEmpty() ? "~" : body;
    }
    return abs ? "/" + body : body;
  }

  // ---- wrappers and nested shells ------------------------------------------------------------

  private record Unwrapped(List<Token> command, ParsedCommand nested) {}

  private static final Set<String> SUDO_WITH_ARG =
      Set.of("-u", "-g", "-C", "-D", "-h", "-p", "-r", "-t", "-T", "-U");
  private static final Set<String> ENV_WITH_ARG = Set.of("-u", "-C");
  private static final Set<String> TIME_WITH_ARG = Set.of("-f", "-o");
  private static final Set<String> NICE_WITH_ARG = Set.of("-n");
  private static final Set<String> TIMEOUT_WITH_ARG =
      Set.of("-s", "-k", "--signal", "--kill-after");
  private static final Set<String> XARGS_WITH_ARG =
      Set.of("-I", "-n", "-P", "-L", "-d", "-s", "-a", "-E");

  private Unwrapped unwrap(List<Token> argv, List<String> envOut, String stageCwd) {
    List<Token> cur = argv;
    for (int guard = 0; guard < 32 && !cur.isEmpty(); guard++) {
      String name = baseName(cur.get(0).text());
      int i;
      switch (name) {
        case "sudo", "doas" -> i = skip(cur, SUDO_WITH_ARG, envOut);
        case "env" -> i = skip(cur, ENV_WITH_ARG, envOut);
        case "time" -> i = skip(cur, TIME_WITH_ARG, null);
        case "nice" -> i = skip(cur, NICE_WITH_ARG, null);
        case "nohup" -> i = skip(cur, Set.of(), null);
        case "timeout" -> {
          i = skip(cur, TIMEOUT_WITH_ARG, null);
          i = Math.min(i + 1, cur.size());
        }
        case "xargs" -> i = skip(cur, XARGS_WITH_ARG, null);
        default -> {
          if (SHELLS.contains(name)) {
            return unwrapShell(cur, stageCwd);
          }
          return new Unwrapped(cur, null);
        }
      }
      cur = cur.subList(i, cur.size());
    }
    return new Unwrapped(cur, null);
  }

  /** Index of the first word after wrapper options, flags and (optionally) NAME=value pairs. */
  private static int skip(List<Token> cur, Set<String> withArg, List<String> envOut) {
    int i = 1;
    while (i < cur.size()) {
      String t = cur.get(i).text();
      if (t.equals("--")) {
        return i + 1;
      }
      if (t.startsWith("-") && t.length() > 1) {
        i += withArg.contains(t) ? 2 : 1;
        continue;
      }
      if (envOut != null && t.matches("[A-Za-z_][A-Za-z0-9_]*=.*")) {
        envOut.add(t);
        i++;
        continue;
      }
      break;
    }
    return Math.min(i, cur.size());
  }

  private Unwrapped unwrapShell(List<Token> cur, String stageCwd) {
    for (int j = 1; j < cur.size() - 1; j++) {
      String t = cur.get(j).text();
      if (t.matches("-[A-Za-z]*c[A-Za-z]*")) {
        ParsedCommand nested = parse(cur.get(j + 1).text(), stageCwd, depth + 1);
        return new Unwrapped(List.of(), nested);
      }
    }
    return new Unwrapped(cur, null);
  }

  private static String baseName(String path) {
    int slash = path.lastIndexOf('/');
    return slash < 0 ? path : path.substring(slash + 1);
  }

  // ---- lexical helpers -----------------------------------------------------------------------

  private void skipBlanks() {
    while (pos < n) {
      char c = s.charAt(pos);
      if (c == ' ' || c == '\t') {
        pos++;
      } else if (c == '\\' && pos + 1 < n && s.charAt(pos + 1) == '\n') {
        pos += 2;
      } else if (c == '#') {
        while (pos < n && s.charAt(pos) != '\n') {
          pos++;
        }
      } else {
        break;
      }
    }
  }

  private void skipSpaces() {
    while (pos < n && (s.charAt(pos) == ' ' || s.charAt(pos) == '\t')) {
      pos++;
    }
  }

  private static boolean isMeta(char c) {
    return c == ' ' || c == '\t' || c == '\n' || isOperatorChar(c);
  }

  private static boolean isOperatorChar(char c) {
    return c == ';' || c == '&' || c == '|' || c == '(' || c == ')' || c == '<' || c == '>';
  }

  private void error(String message) {
    errors.add(message);
  }
}
