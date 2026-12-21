package ccsa.core.extract;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;

/** The known extractors, sorted by id. Duplicate ids are rejected. */
public final class ExtractorRegistry {

  private final List<Extractor<?>> extractors;

  private ExtractorRegistry(List<Extractor<?>> extractors) {
    this.extractors = List.copyOf(extractors);
  }

  /** Loads every {@link Extractor} listed under {@code META-INF/services} on the class path. */
  public static ExtractorRegistry load() {
    List<Extractor<?>> found = new java.util.ArrayList<>();
    for (Extractor<?> e : ServiceLoader.load(Extractor.class)) {
      found.add(e);
    }
    return of(found);
  }

  /**
   * A registry of the given extractors.
   *
   * @throws IllegalStateException when two extractors share an id
   */
  public static ExtractorRegistry of(Collection<? extends Extractor<?>> all) {
    Set<String> seen = new HashSet<>();
    for (Extractor<?> e : all) {
      if (!seen.add(e.id())) {
        throw new IllegalStateException("duplicate extractor id " + e.id());
      }
    }
    List<Extractor<?>> sorted = new java.util.ArrayList<>(all);
    sorted.sort(Comparator.comparing(Extractor::id));
    return new ExtractorRegistry(sorted);
  }

  /** The extractors, sorted by id. */
  public List<Extractor<?>> all() {
    return extractors;
  }

  /** The extractor with the given id, if registered. */
  public Optional<Extractor<?>> byId(String id) {
    return extractors.stream().filter(e -> e.id().equals(id)).findFirst();
  }
}
