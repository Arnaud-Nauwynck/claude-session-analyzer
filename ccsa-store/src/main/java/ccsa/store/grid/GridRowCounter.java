package ccsa.store.grid;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The {@code lastRow} value of an infinite grid: a row count cached per filter key for 30 seconds.
 *
 * <p>The count runs asynchronously on a virtual thread. If it is not ready within the wait time,
 * {@link #lastRow} returns -1, which the infinite row model treats as "unknown yet".
 */
public final class GridRowCounter implements AutoCloseable {

  /** How long a count stays valid. */
  public static final Duration TTL = Duration.ofSeconds(30);

  private static final int PRUNE_THRESHOLD = 1024;

  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Map<Object, Entry> entries = new ConcurrentHashMap<>();
  private final Duration wait;
  private final LongSupplier nanoTime;

  /**
   * @param wait how long a request waits for a count that is still running; zero never waits
   * @param nanoTime the monotonic clock, injectable for tests
   */
  public GridRowCounter(Duration wait, LongSupplier nanoTime) {
    this.wait = wait;
    this.nanoTime = nanoTime;
  }

  /** A counter that waits up to 200 ms and uses the system's monotonic clock. */
  public GridRowCounter() {
    this(Duration.ofMillis(200), System::nanoTime);
  }

  /**
   * The row count for {@code key}, or -1 while it is still being counted.
   *
   * @param key the filter key, see {@link GridQueryTranslator#countKey}
   * @param count runs the COUNT(*) query
   */
  public long lastRow(Object key, Supplier<Long> count) {
    long now = nanoTime.getAsLong();
    Entry e = entries.get(key);
    if (e == null || (e.future.isDone() && (e.expired(now) || e.failed()))) {
      e = start(now, count);
      entries.put(key, e);
    }
    try {
      return e.future.get(wait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException e1) {
      return -1;
    } catch (InterruptedException e1) {
      Thread.currentThread().interrupt();
      return -1;
    } catch (ExecutionException e1) {
      entries.remove(key, e);
      throw new IllegalStateException("row count failed", e1.getCause());
    }
  }

  /** Forgets all cached counts. */
  public void clear() {
    entries.clear();
  }

  @Override
  public void close() {
    executor.close();
  }

  private Entry start(long now, Supplier<Long> count) {
    if (entries.size() > PRUNE_THRESHOLD) {
      entries.values().removeIf(x -> x.future.isDone() && x.expired(now));
    }
    CompletableFuture<Long> f = CompletableFuture.supplyAsync(count, executor);
    return new Entry(f, now + TTL.toNanos());
  }

  private record Entry(CompletableFuture<Long> future, long expiresAt) {

    boolean expired(long now) {
      return now - expiresAt >= 0;
    }

    boolean failed() {
      return future.isCompletedExceptionally();
    }
  }
}
