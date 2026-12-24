package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.pattern.PatternDef;
import ccsa.core.pattern.PatternLibrary;
import ccsa.core.pattern.ResultFilter;
import ccsa.core.pattern.Syntax;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Changes of the pattern table that are all or nothing. */
class PatternCatalogTest {

  @TempDir Path dir;

  private static PatternDef def(String name) {
    return new PatternDef(
        name, null, "Bash", Syntax.REGEX, name, null, ResultFilter.ANY, 0, true, 1);
  }

  @Test
  void aFailingImportChangesNothing() {
    try (Database db = Database.open(dir.resolve("home"))) {
      PatternCatalog.insert(db, def("a"));
      long a = PatternCatalog.findByName(db, "a").orElseThrow().id();

      assertThatThrownBy(
              () -> PatternCatalog.apply(db, List.of(def("b"), def("b")), Map.of(), List.of(a)))
          .isInstanceOf(RuntimeException.class);

      assertThat(PatternCatalog.list(db)).extracting(s -> s.def().name()).containsExactly("a");
      assertThat(PatternCatalog.pendingDeletions(db)).isEmpty();
    }
  }

  @Test
  void aDeletionIsRememberedAndABuiltinStaysBuiltin() {
    try (Database db = Database.open(dir.resolve("home"))) {
      PatternDef builtin = PatternLibrary.builtinFile().patterns().get(0);
      PatternCatalog.apply(db, List.of(builtin, def("mine")), Map.of(), List.of());
      assertThat(PatternCatalog.findByName(db, builtin.name()).orElseThrow().builtin()).isTrue();
      assertThat(PatternCatalog.findByName(db, "mine").orElseThrow().builtin()).isFalse();

      long id = PatternCatalog.findByName(db, "mine").orElseThrow().id();
      PatternCatalog.apply(db, List.of(), Map.of(), List.of(id));

      assertThat(PatternCatalog.pendingDeletions(db))
          .extracting(s -> s.def().name(), s -> s.def().enabled())
          .containsExactly(org.assertj.core.groups.Tuple.tuple("mine", false));
    }
  }
}
