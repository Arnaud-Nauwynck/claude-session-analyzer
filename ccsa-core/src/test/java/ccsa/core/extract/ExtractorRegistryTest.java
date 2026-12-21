package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ExtractorRegistryTest {

  @Test
  void serviceLoaderDiscoversTheDummyExtractor() {
    ExtractorRegistry registry = ExtractorRegistry.load();

    assertThat(registry.byId(DummyExtractor.ID)).isPresent();
    assertThat(registry.all()).extracting(Extractor::id).contains(DummyExtractor.ID);
  }

  @Test
  void extractorsAreSortedByIdAndRowTypeIsKept() {
    ExtractorRegistry registry = ExtractorRegistry.of(List.of(new Named("E02"), new Named("E01")));

    assertThat(registry.all()).extracting(Extractor::id).containsExactly("E01", "E02");
    assertThat(registry.byId("E02").orElseThrow().rowType()).isEqualTo(Named.Row.class);
  }

  @Test
  void duplicateIdsAreRejected() {
    assertThatThrownBy(() -> ExtractorRegistry.of(List.of(new Named("E01"), new Named("E01"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("E01");
  }

  /** A stub extractor, used only to test the registry. */
  private record Named(String id) implements Extractor<Named.Row> {
    record Row(String sessionId, String entryUuid) {}

    @Override
    public String id() {
      return id;
    }

    @Override
    public Class<Row> rowType() {
      return Row.class;
    }

    @Override
    public Stream<Row> extract(Session s, ExtractContext c) {
      return Stream.empty();
    }
  }
}
