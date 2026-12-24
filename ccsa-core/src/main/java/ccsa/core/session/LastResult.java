package ccsa.core.session;

import java.lang.ref.WeakReference;
import java.util.function.Supplier;

/**
 * Remembers, per thread, the last result computed from a pair of objects, compared by identity. The
 * extractors of one session ask for the same derived lists one after the other on one thread, and
 * this computes each only once. The result must be immutable and must not depend on anything that
 * changes.
 */
public final class LastResult<V> {

  private record Entry<V>(WeakReference<Object> first, WeakReference<Object> second, V value) {}

  private final ThreadLocal<Entry<V>> last = new ThreadLocal<>();

  /** The result for {@code first} and {@code second}, computed if it is not the last one. */
  public V get(Object first, Object second, Supplier<V> compute) {
    Entry<V> e = last.get();
    if (e != null && e.first().refersTo(first) && e.second().refersTo(second)) {
      return e.value();
    }
    V value = compute.get();
    last.set(new Entry<>(new WeakReference<>(first), new WeakReference<>(second), value));
    return value;
  }
}
