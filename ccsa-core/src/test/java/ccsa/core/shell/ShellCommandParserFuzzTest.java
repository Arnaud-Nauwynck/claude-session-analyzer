package ccsa.core.shell;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.shell.ParsedCommand.Stage;
import ccsa.core.shell.ParsedCommand.Statement;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Fuzz tests for {@link ShellCommandParser}. Random command strings are built from shell
 * metacharacters and command words. Parsing must never report an internal error, must be
 * deterministic, and must return well-formed statements.
 */
class ShellCommandParserFuzzTest {

  private static final List<String> WORDS =
      List.of(
          "cd", "pushd", "popd", "sudo", "env", "time", "timeout", "xargs", "bash", "sh", "-c",
          "-i", "rm", "mv", "sed", "-i", "FOO=1", "/tmp/x", "~/a", "../b", "$HOME", "$(", ")", "`",
          "(", "{", "}", "'", "\"", "\\", "|", "|&", "||", "&&", "&", ";", "\n", "<<EOF", "EOF",
          "<", ">", ">>", "2>&1", "&>", "\t");

  @Provide
  Arbitrary<String> commands() {
    Arbitrary<String> token =
        Arbitraries.oneOf(
            Arbitraries.of(WORDS),
            Arbitraries.strings().withChars("ab /=\"'\\$`;|&()<>\n").ofMaxLength(4));
    return token.list().ofMaxSize(25).map(parts -> String.join(" ", parts));
  }

  @Property(tries = 3000)
  void neverReportsInternalErrorAndIsDeterministic(@ForAll("commands") String command) {
    ParsedCommand first = ShellCommandParser.parse(command, "/r");
    ParsedCommand second = ShellCommandParser.parse(command, "/r");

    assertThat(first).isNotNull();
    assertThat(first.errors()).noneMatch(e -> e.startsWith("internal error"));
    assertThat(first).isEqualTo(second);
    assertThat(first.hasErrors()).isEqualTo(!first.errors().isEmpty());
    assertWellFormed(first);
  }

  @Property(tries = 1000)
  void unknownWorkingDirectoryIsAccepted(@ForAll("commands") String command) {
    ParsedCommand r = ShellCommandParser.parse(command, null);
    assertThat(r).isNotNull();
    assertThat(r.errors()).noneMatch(e -> e.startsWith("internal error"));
    assertWellFormed(r);
  }

  @Property(tries = 1)
  void nullAndEmptyInputGiveNoStatements() {
    assertThat(ShellCommandParser.parse(null, "/r").statements()).isEmpty();
    assertThat(ShellCommandParser.parse("", "/r").statements()).isEmpty();
  }

  @Property(tries = 500)
  void deeplyNestedShellWrappersStayBounded(@ForAll("commands") String inner) {
    String nested = inner;
    for (int i = 0; i < 20; i++) {
      nested = "bash -c '" + nested.replace("'", "") + "'";
    }
    ParsedCommand r = ShellCommandParser.parse(nested, "/r");
    assertThat(r).isNotNull();
    assertThat(r.errors()).noneMatch(e -> e.startsWith("internal error"));
    assertWellFormed(r);
  }

  private static void assertWellFormed(ParsedCommand pc) {
    for (Statement st : pc.statements()) {
      assertThat(st.pipeline()).isNotEmpty();
      for (Stage sg : st.pipeline()) {
        assertThat(sg.argv()).isNotNull();
        assertThat(sg.command()).isNotNull();
        assertThat(sg.redirects()).isNotNull();
        assertThat(sg.env()).isNotNull();
        assertThat(sg.subshell()).isNotNull();
      }
    }
  }
}
