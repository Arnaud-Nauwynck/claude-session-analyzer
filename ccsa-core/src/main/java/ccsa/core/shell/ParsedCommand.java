package ccsa.core.shell;

import java.util.List;

/**
 * A parsed shell command line. Parsing never throws: problems are listed in {@link #errors()} and
 * whatever could be read is still returned.
 *
 * @param statements the command list, in order
 * @param errors problems found (unbalanced quotes, unterminated heredocs, stray operators)
 */
public record ParsedCommand(List<Statement> statements, List<String> errors) {

  public ParsedCommand {
    statements = List.copyOf(statements);
    errors = List.copyOf(errors);
  }

  public boolean hasErrors() {
    return !errors.isEmpty();
  }

  /**
   * One element of a command list.
   *
   * @param pipeline the stages joined by {@code |} or {@code |&}
   * @param joiner the operator after this statement: {@code ;}, {@code &&}, {@code ||}, {@code &},
   *     or {@code \n}; null for the last one
   */
  public record Statement(List<Stage> pipeline, String joiner) {
    public Statement {
      pipeline = List.copyOf(pipeline);
    }
  }

  /**
   * One simple command with its redirections.
   *
   * @param cwd the working directory in effect for this stage, as written (absolute, or starting
   *     with {@code ~}); null when it cannot be known statically
   * @param env {@code NAME=value} assignments before the command, including those unwrapped from
   *     {@code env} and {@code sudo}
   * @param argv the words as written, including any wrapper words
   * @param command {@code argv} with wrapper words ({@code sudo}, {@code env}, {@code time}, ...)
   *     removed; empty for {@code bash -c} (see {@link #nested()})
   * @param redirects redirections in order
   * @param pipeOp {@code |} or {@code |&} to the next stage, or null if last
   * @param subshell the statements inside {@code ( ... )}, or empty
   * @param nested the parsed script of {@code bash -c '...'} (or sh, zsh, dash), or null
   */
  public record Stage(
      String cwd,
      List<String> env,
      List<Token> argv,
      List<Token> command,
      List<Redirect> redirects,
      String pipeOp,
      List<Statement> subshell,
      ParsedCommand nested) {

    public Stage {
      env = List.copyOf(env);
      argv = List.copyOf(argv);
      command = List.copyOf(command);
      redirects = List.copyOf(redirects);
      subshell = List.copyOf(subshell);
    }

    /** The command word after unwrapping, or null when there is none. */
    public String commandName() {
      return command.isEmpty() ? null : command.get(0).text();
    }
  }

  /**
   * A word after quote removal.
   *
   * @param text the value after quote removal; $VAR, $(...) and backticks are kept literally
   * @param quoted whether any quoting was used
   * @param hasExpansion whether the word contains {@code $} or a backtick (not expanded here)
   * @param hasGlob whether an unquoted glob character ({@code * ? [}) appears
   */
  public record Token(String text, boolean quoted, boolean hasExpansion, boolean hasGlob) {}

  /**
   * A redirection.
   *
   * @param op the operator, with any fd prefix: {@code >}, {@code >>}, {@code <}, {@code 2>},
   *     {@code &>}, {@code 2>&1} (no target), {@code <<}, {@code <<-}, {@code <<<}
   * @param target the target word, or the heredoc delimiter; null for {@code 2>&1}
   * @param heredocBody the heredoc body (not tokenized), or null
   */
  public record Redirect(String op, Token target, String heredocBody) {}
}
