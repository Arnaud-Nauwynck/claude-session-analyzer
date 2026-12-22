package ccsa.store.grid;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class GridRowCounterTest {

  @Test
  void countIsCachedPerKeyForThirtySeconds() {
    AtomicLong clock = new AtomicLong(0);
    AtomicInteger runs = new AtomicInteger();
    try (GridRowCounter counter = new GridRowCounter(Duration.ofSeconds(5), clock::get)) {
      Supplier<Long> base =
          () -> {
            runs.incrementAndGet();
            return 42L;
          };
      Supplier<Long> other =
          () -> {
            runs.incrementAndGet();
            return 7L;
          };
      assertThat(counter.lastRow("k", base)).isEqualTo(42L);
      assertThat(counter.lastRow("k", base)).isEqualTo(42L);
      assertThat(runs.get()).isEqualTo(1);

      clock.set(GridRowCounter.TTL.toNanos() - 1);
      assertThat(counter.lastRow("k", base)).isEqualTo(42L);
      assertThat(runs.get()).isEqualTo(1);

      clock.set(GridRowCounter.TTL.toNanos());
      assertThat(counter.lastRow("k", other)).isEqualTo(7L);
      assertThat(runs.get()).isEqualTo(2);
    }
  }

  @Test
  void returnsMinusOneWhileTheCountIsStillRunning() throws InterruptedException {
    CountDownLatch release = new CountDownLatch(1);
    try (GridRowCounter counter = new GridRowCounter(Duration.ZERO, () -> 0L)) {
      long first =
          counter.lastRow(
              "slow",
              () -> {
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                return 9L;
              });
      assertThat(first).isEqualTo(-1L);
      release.countDown();
      long second = -1;
      for (int i = 0; i < 200 && second == -1; i++) {
        second = counter.lastRow("slow", () -> 9L);
        if (second == -1) {
          Thread.sleep(10);
        }
      }
      assertThat(second).isEqualTo(9L);
    }
  }
}
