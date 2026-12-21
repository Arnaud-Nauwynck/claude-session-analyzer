package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCalls;
import java.util.stream.Stream;

/**
 * Test-only extractor, registered through {@code META-INF/services}: one row per tool call. It
 * exercises the SPI, the golden harness and the invariant suite.
 */
public final class DummyExtractor implements Extractor<DummyExtractor.Row> {

  public static final String ID = "X01";

  /** One tool call. */
  public record Row(String sessionId, String entryUuid, String toolUseId, String status) {}

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<Row> rowType() {
    return Row.class;
  }

  @Override
  public Stream<Row> extract(Session session, ExtractContext ctx) {
    return ToolCalls.pair(session).stream()
        .filter(c -> c.entryUuid() != null)
        .map(c -> new Row(session.id(), c.entryUuid(), c.toolUseId(), c.status().name()));
  }
}
