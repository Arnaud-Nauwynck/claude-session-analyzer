package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Which arguments of {@code ccsa.jar} start the server and which run the command line. */
class LauncherTest {

  @Test
  void noArgumentsOrServerOptionsStartTheServer() {
    assertThat(Launcher.isCommandLine(new String[0])).isFalse();
    assertThat(Launcher.isCommandLine(new String[] {"--server.port=8080"})).isFalse();
    assertThat(Launcher.isCommandLine(new String[] {"--ccsa.token=t", "--debug"})).isFalse();
  }

  @Test
  void subcommandsAndHelpRunTheCommandLine() {
    assertThat(Launcher.isCommandLine(new String[] {"index"})).isTrue();
    assertThat(Launcher.isCommandLine(new String[] {"index", "--rebuild"})).isTrue();
    assertThat(Launcher.isCommandLine(new String[] {"--help"})).isTrue();
    assertThat(Launcher.isCommandLine(new String[] {"-V"})).isTrue();
    assertThat(Launcher.isCommandLine(new String[] {"--version"})).isTrue();
  }
}
