package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import java.util.stream.Stream;

/**
 * A computed extract: rows derived from one assembled session.
 *
 * <p>Implementations are discovered with {@link java.util.ServiceLoader}, so a third-party jar can
 * add one by listing its class in {@code META-INF/services/ccsa.core.extract.Extractor}. Output
 * must be deterministic: the same session and context give the same rows in the same order. Every
 * row carries a non-null {@code sessionId} and {@code entryUuid}.
 *
 * @param <R> the row type; its record components become columns and JSON fields
 */
public interface Extractor<R extends Record> {

  /** The extract id, such as {@code E04}. Unique across all extractors. */
  String id();

  /** The row type; drives the DB schema and the API/grid column definitions. */
  Class<R> rowType();

  /** The rows of one session, in a deterministic order. */
  Stream<R> extract(Session session, ExtractContext ctx);
}
