package ccsa.core.shell;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.shell.ParsedCommand.Stage;
import ccsa.core.shell.ParsedCommand.Statement;
import ccsa.core.shell.ParsedCommand.Token;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ShellCommandParserTest {

  private static final String CWD = "/r";

  /** Compact rendering: [cwd] env words redirects, pipes and joiners as typed. */
  static String render(ParsedCommand pc) {
    StringBuilder sb = new StringBuilder();
    for (Statement st : pc.statements()) {
      for (Stage sg : st.pipeline()) {
        sb.append(renderStage(sg));
        if (sg.pipeOp() != null) {
          sb.append(' ').append(sg.pipeOp()).append(' ');
        }
      }
      if (st.joiner() != null) {
        sb.append(st.joiner().equals("\n") ? "\n" : " " + st.joiner() + " ");
      }
    }
    return sb.toString().trim();
  }

  private static String renderStage(Stage sg) {
    if (!sg.subshell().isEmpty()) {
      return "(" + render(new ParsedCommand(sg.subshell(), List.of())) + ")";
    }
    List<String> parts = new ArrayList<>();
    parts.add("[" + (sg.cwd() == null ? "?" : sg.cwd()) + "]");
    parts.addAll(sg.env());
    for (Token t : sg.argv()) {
      parts.add(t.text());
    }
    for (ParsedCommand.Redirect r : sg.redirects()) {
      parts.add(r.target() == null ? r.op() : r.op() + " " + r.target().text());
    }
    return String.join(" ", parts);
  }

  static Stream<Arguments> cases() {
    return Stream.of(
        // plain lists and pipelines
        Arguments.of("ls -la", "[/r] ls -la"),
        Arguments.of("echo hi; ls", "[/r] echo hi ; [/r] ls"),
        Arguments.of("a && b || c", "[/r] a && [/r] b || [/r] c"),
        Arguments.of("a | b |& c", "[/r] a | [/r] b |& [/r] c"),
        Arguments.of("a &", "[/r] a &"),
        Arguments.of("a ;; b", "[/r] a ; [/r] b"),
        Arguments.of("ls\n\n\necho", "[/r] ls\n[/r] echo"),
        Arguments.of("ls \\\n -la", "[/r] ls -la"),
        Arguments.of("", ""),
        Arguments.of("   ", ""),
        Arguments.of("if true; then ls; fi", "[/r] if true ; [/r] then ls ; [/r] fi"),
        // quoting
        Arguments.of("echo 'a b' \"c d\"", "[/r] echo a b c d"),
        Arguments.of("echo \"x\\\"y\"", "[/r] echo x\"y"),
        Arguments.of("echo a\\ b", "[/r] echo a b"),
        Arguments.of("echo 'it''s'", "[/r] echo its"),
        Arguments.of("echo $'a\\tb'", "[/r] echo a\tb"),
        Arguments.of("echo a\\\nb", "[/r] echo ab"),
        Arguments.of("echo \"a;b\"", "[/r] echo a;b"),
        Arguments.of("echo $HOME", "[/r] echo $HOME"),
        Arguments.of("echo \"$HOME\"", "[/r] echo $HOME"),
        Arguments.of("echo \\$HOME", "[/r] echo $HOME"),
        Arguments.of("echo $(date)", "[/r] echo $(date)"),
        Arguments.of("echo `date`", "[/r] echo `date`"),
        Arguments.of("echo \"$(echo a b)\"", "[/r] echo $(echo a b)"),
        Arguments.of("ls *.java", "[/r] ls *.java"),
        // comments
        Arguments.of("# comment\nls", "[/r] ls"),
        Arguments.of("ls # trailing", "[/r] ls"),
        Arguments.of("echo a#b", "[/r] echo a#b"),
        // redirections
        Arguments.of("a > out.txt", "[/r] a > out.txt"),
        Arguments.of("a >> out.txt 2>&1", "[/r] a >> out.txt 2>&1"),
        Arguments.of("a 2> err.log", "[/r] a 2> err.log"),
        Arguments.of("a &> both", "[/r] a &> both"),
        Arguments.of("a < in.txt", "[/r] a < in.txt"),
        Arguments.of("a <<< 'here'", "[/r] a <<< here"),
        Arguments.of("echo a >&2", "[/r] echo a 1>&2"),
        Arguments.of("> out.txt echo hi", "[/r] echo hi > out.txt"),
        // heredocs
        Arguments.of("cat <<EOF\nline1\nline2\nEOF\necho done", "[/r] cat << EOF\n[/r] echo done"),
        Arguments.of("cat <<'EOF'\n$x\nEOF", "[/r] cat << EOF"),
        Arguments.of("cat <<-EOF\n\tx\n\tEOF\nls", "[/r] cat <<- EOF\n[/r] ls"),
        Arguments.of("cat <<A; cat <<B\na\nA\nb\nB\nls", "[/r] cat << A ; [/r] cat << B\n[/r] ls"),
        // cd and directory tracking
        Arguments.of(
            "cd src && sed -i s/x/y/ f.txt", "[/r] cd src && [/r/src] sed -i s/x/y/ f.txt"),
        Arguments.of("cd /tmp && ls", "[/r] cd /tmp && [/tmp] ls"),
        Arguments.of("cd a/b/../c && pwd", "[/r] cd a/b/../c && [/r/a/c] pwd"),
        Arguments.of("cd - && ls", "[/r] cd - && [?] ls"),
        Arguments.of("cd $DIR && ls", "[/r] cd $DIR && [?] ls"),
        Arguments.of("cd ~/proj && ls", "[/r] cd ~/proj && [~/proj] ls"),
        Arguments.of("cd x; ls", "[/r] cd x ; [/r/x] ls"),
        Arguments.of("cd -P sub && ls", "[/r] cd -P sub && [/r/sub] ls"),
        Arguments.of("cd / && cd .. && ls", "[/r] cd / && [/] cd .. && [/] ls"),
        Arguments.of("cd && ls", "[/r] cd && [~] ls"),
        Arguments.of("cd a | ls", "[/r] cd a | [/r] ls"),
        Arguments.of("cd a & ls", "[/r] cd a & [/r] ls"),
        Arguments.of(
            "pushd lib && ls; popd && ls",
            "[/r] pushd lib && [/r/lib] ls ; [/r/lib] popd && [/r] ls"),
        Arguments.of("popd && ls", "[/r] popd && [?] ls"),
        // subshells
        Arguments.of("(cd sub && ls) && pwd", "([/r] cd sub && [/r/sub] ls) && [/r] pwd"),
        Arguments.of("(a; b) | c", "([/r] a ; [/r] b) | [/r] c"),
        // environment assignments
        Arguments.of("FOO=bar cmd arg", "[/r] FOO=bar cmd arg"),
        Arguments.of("a=1 b=2", "[/r] a=1 b=2"),
        Arguments.of("echo a=1", "[/r] echo a=1"),
        Arguments.of("\"FOO=bar\" cmd", "[/r] FOO=bar cmd"),
        // wrappers keep their words in argv (see the command tests below)
        Arguments.of("sudo ls -la", "[/r] sudo ls -la"),
        Arguments.of("env FOO=1 python x.py", "[/r] FOO=1 env FOO=1 python x.py"),
        // errors: parsing still returns what it could read
        Arguments.of("echo \"unclosed", "[/r] echo unclosed"),
        Arguments.of("| ls", "[/r] ls"),
        Arguments.of("a )", "[/r] a"),
        Arguments.of("echo 'open", "[/r] echo open"));
  }

  @ParameterizedTest(name = "case {index}")
  @MethodSource("cases")
  void rendersStructure(String command, String expected) {
    assertThat(render(ShellCommandParser.parse(command, CWD))).isEqualTo(expected);
  }

  @Test
  void quotedAndUnquotedFlagsAreReported() {
    Token t = firstArgv("echo \"$HOME\"", 1);
    assertThat(t.quoted()).isTrue();
    assertThat(t.hasExpansion()).isTrue();

    assertThat(firstArgv("echo \\$HOME", 1).hasExpansion()).isFalse();
    assertThat(firstArgv("echo $HOME", 1).hasExpansion()).isTrue();
    assertThat(firstArgv("echo $HOME", 1).quoted()).isFalse();
    assertThat(firstArgv("ls *.java", 1).hasGlob()).isTrue();
    assertThat(firstArgv("ls '*.java'", 1).hasGlob()).isFalse();
  }

  @Test
  void assignmentsAreSeparatedFromTheCommand() {
    Stage st =
        ShellCommandParser.parse("FOO=bar BAR=\"x y\" cmd arg", CWD)
            .statements()
            .get(0)
            .pipeline()
            .get(0);
    assertThat(st.env()).containsExactly("FOO=bar", "BAR=x y");
    assertThat(st.commandName()).isEqualTo("cmd");
  }

  @Test
  void wrappersAreUnwrappedToTheCommand() {
    assertThat(command("sudo -u root rm -rf x")).containsExactly("rm", "-rf", "x");
    assertThat(command("time -p make test")).containsExactly("make", "test");
    assertThat(command("nice -n 10 gcc a.c")).containsExactly("gcc", "a.c");
    assertThat(command("timeout 5s sed -i s/a/b/ f")).containsExactly("sed", "-i", "s/a/b/", "f");
    assertThat(command("timeout -s KILL 10 ls")).containsExactly("ls");
    assertThat(command("xargs -I {} rm {}")).containsExactly("rm", "{}");
    assertThat(command("nohup /usr/bin/make all")).containsExactly("/usr/bin/make", "all");
  }

  @Test
  void envAndSudoAssignmentsAreUnwrapped() {
    Stage env =
        ShellCommandParser.parse("env FOO=1 BAR=2 python x.py", CWD)
            .statements()
            .get(0)
            .pipeline()
            .get(0);
    assertThat(env.env()).containsExactly("FOO=1", "BAR=2"); // unwrapped from env
    assertThat(env.command().stream().map(Token::text).toList()).containsExactly("python", "x.py");
    Stage sudo =
        ShellCommandParser.parse("sudo FOO=1 cmd", CWD).statements().get(0).pipeline().get(0);
    assertThat(sudo.command().stream().map(Token::text).toList()).containsExactly("cmd");
  }

  @Test
  void bashDashCParsesTheScriptRecursively() {
    Stage st =
        ShellCommandParser.parse("bash -c 'rm -rf build && ls'", CWD)
            .statements()
            .get(0)
            .pipeline()
            .get(0);
    assertThat(st.command()).isEmpty();
    assertThat(st.nested()).isNotNull();
    assertThat(render(st.nested())).isEqualTo("[/r] rm -rf build && [/r] ls");

    Stage cd =
        ShellCommandParser.parse("sh -lc \"cd sub && sed -i x y\"", CWD)
            .statements()
            .get(0)
            .pipeline()
            .get(0);
    assertThat(render(cd.nested())).isEqualTo("[/r] cd sub && [/r/sub] sed -i x y");
  }

  @Test
  void heredocBodyIsCapturedNotTokenized() {
    ParsedCommand pc =
        ShellCommandParser.parse("cat <<EOF\nrm -rf /\n$(boom)\nEOF\necho done", CWD);
    ParsedCommand.Redirect r = pc.statements().get(0).pipeline().get(0).redirects().get(0);
    assertThat(r.op()).isEqualTo("<<");
    assertThat(r.target().text()).isEqualTo("EOF");
    assertThat(r.heredocBody()).isEqualTo("rm -rf /\n$(boom)\n");
    assertThat(pc.statements()).hasSize(2);
    assertThat(pc.errors()).isEmpty();
  }

  @Test
  void tabStrippedHeredocDelimiterMatchesIndented() {
    ParsedCommand.Redirect r =
        ShellCommandParser.parse("cat <<-EOF\n\tbody\n\tEOF\n", CWD)
            .statements()
            .get(0)
            .pipeline()
            .get(0)
            .redirects()
            .get(0);
    assertThat(r.heredocBody()).isEqualTo("\tbody\n");
  }

  @Test
  void unterminatedConstructsAreReportedNotThrown() {
    assertThat(ShellCommandParser.parse("echo \"unclosed", CWD).errors()).isNotEmpty();
    assertThat(ShellCommandParser.parse("echo 'open", CWD).errors()).isNotEmpty();
    assertThat(ShellCommandParser.parse("cat <<EOF\nno end", CWD).errors()).isNotEmpty();
    assertThat(ShellCommandParser.parse("(ls", CWD).errors()).isNotEmpty();
    assertThat(ShellCommandParser.parse("echo $(ls", CWD).errors()).isNotEmpty();
    assertThat(ShellCommandParser.parse("ls", CWD).errors()).isEmpty();
  }

  @Test
  void nullCommandAndNullCwdAreAccepted() {
    assertThat(render(ShellCommandParser.parse(null, CWD))).isEmpty();
    assertThat(render(ShellCommandParser.parse("cd x && ls", null)))
        .isEqualTo("[?] cd x && [?] ls");
  }

  @Test
  void parsingIsDeterministic() {
    String cmd = "cd a && (b | c) ; FOO=1 sudo rm -f x 2>&1 ; cat <<E\nbody\nE";
    assertThat(ShellCommandParser.parse(cmd, CWD)).isEqualTo(ShellCommandParser.parse(cmd, CWD));
  }

  /** Random input must never throw; any internal failure would show up as an internal error. */
  @Test
  void randomInputNeverThrowsOrReportsInternalErrors() {
    String alphabet = "ab _;|&<>()'\"\\$`#\n\t*?[]{}=-/.~0123>>&&||";
    Random rnd = new Random(42);
    for (int i = 0; i < 5_000; i++) {
      StringBuilder sb = new StringBuilder();
      int len = rnd.nextInt(60);
      for (int k = 0; k < len; k++) {
        sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
      }
      ParsedCommand pc = ShellCommandParser.parse(sb.toString(), CWD);
      assertThat(pc.errors()).noneMatch(e -> e.startsWith("internal error"));
    }
  }

  private static Token firstArgv(String command, int index) {
    return ShellCommandParser.parse(command, CWD)
        .statements()
        .get(0)
        .pipeline()
        .get(0)
        .argv()
        .get(index);
  }

  private static List<String> command(String line) {
    Stage st = ShellCommandParser.parse(line, CWD).statements().get(0).pipeline().get(0);
    return st.command().stream().map(Token::text).toList();
  }
}
