package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StoreTest {
  @Test
  void homeDirName() {
    assertThat(Store.homeDirName()).isEqualTo(".ccsa");
  }
}
