package ccsa.core.session;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SessionDisplayNameTest {

  @Test
  void usesTheLastSegmentOfTheRealCwd() {
    assertThat(Session.displayNameOf("/home/user/proj", "-home-user-proj")).isEqualTo("proj");
    assertThat(Session.displayNameOf("/home/user/my-app/", "-home-user-my-app"))
        .isEqualTo("my-app");
  }

  @Test
  void keepsDashesThatTheEncodedDirNameWouldLose() {
    // The encoded dir "-home-user-my-app" cannot tell "my-app" from "my/app"; the cwd can.
    assertThat(Session.displayNameOf("/home/user/my.app", "-home-user-my-app")).isEqualTo("my.app");
  }

  @Test
  void fallsBackToTheEncodedDirWithoutAUsableCwd() {
    assertThat(Session.displayNameOf(null, "-home-user-proj")).isEqualTo("-home-user-proj");
    assertThat(Session.displayNameOf("  ", "-home-user-proj")).isEqualTo("-home-user-proj");
    assertThat(Session.displayNameOf("/", "-")).isEqualTo("-");
    assertThat(Session.displayNameOf(null, null)).isEmpty();
  }
}
