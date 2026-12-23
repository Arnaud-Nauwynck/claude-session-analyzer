package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.shell.ParsedCommand;
import ccsa.core.shell.ShellCommandParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class BashExtractorTest {

  private static List<String> targets(String command) {
    ParsedCommand parsed = ShellCommandParser.parse(command, "/work/repo");
    return BashExtractor.writeTargets(parsed).stream().map(BashExtractor.WriteTarget::raw).toList();
  }

  /** Acceptance criterion of E06. */
  @Test
  void redirectAndSedInPlaceGiveBothTargets() {
    assertThat(targets("echo x > a.txt && sed -i s/a/b/ b.txt")).containsExactly("a.txt", "b.txt");
  }

  @Test
  void appendRedirectCountsAndFdDuplicationDoesNot() {
    assertThat(targets("make >> log.txt 2>&1")).containsExactly("log.txt");
    assertThat(targets("cmd > /dev/null")).isEmpty();
    assertThat(targets("cat < input.txt")).isEmpty();
  }

  @Test
  void sedWithoutInPlaceWritesNothing() {
    assertThat(targets("sed s/a/b/ file.txt")).isEmpty();
    assertThat(targets("sed -n 1p file.txt")).isEmpty();
  }

  @Test
  void sedWithExpressionOptionTakesEveryPositionalAsFile() {
    assertThat(targets("sed -i -e s/a/b/ one.txt two.txt")).containsExactly("one.txt", "two.txt");
    assertThat(targets("sed -i.bak s/a/b/ three.txt")).containsExactly("three.txt");
  }

  @Test
  void teeRmMvCpTargets() {
    assertThat(targets("echo hi | tee -a out.txt")).containsExactly("out.txt");
    assertThat(targets("rm -rf build dist")).containsExactly("build", "dist");
    assertThat(targets("mv old.txt new.txt")).containsExactly("new.txt");
    assertThat(targets("cp src.txt dst/")).containsExactly("dst/");
    assertThat(targets("mv only")).isEmpty();
  }

  @Test
  void nestedBashScriptIsParsed() {
    assertThat(targets("bash -c 'echo x > inner.txt'")).containsExactly("inner.txt");
  }

  @Test
  void firstProgramIsTheBasenameOfTheFirstWord() {
    assertThat(BashExtractor.firstProgram(ShellCommandParser.parse("/usr/bin/git status", null)))
        .isEqualTo("git");
    assertThat(BashExtractor.firstProgram(ShellCommandParser.parse("", null))).isNull();
  }

  @Test
  void firstProgramIsNullWhenTooLongToBeAProgramName() {
    String word = "'ls 2>/dev/null && echo " + "x".repeat(300) + "'";
    assertThat(BashExtractor.firstProgram(ShellCommandParser.parse(word, null))).isNull();
  }
}
