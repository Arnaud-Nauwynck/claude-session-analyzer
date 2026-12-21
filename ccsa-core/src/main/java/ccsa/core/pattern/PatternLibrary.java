package ccsa.core.pattern;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;

/**
 * The built-in pattern pack, and the effective pattern set of a user file: the pack (unless the
 * file turns it off) with the file's own patterns, where a same-named pattern replaces the built-in
 * one.
 */
public final class PatternLibrary {

  /** Classpath location of the built-in pack. */
  public static final String BUILTIN_RESOURCE = "/ccsa/builtin-patterns.yaml";

  private static volatile PatternFile builtin;

  private PatternLibrary() {}

  /** The built-in pack as a pattern file, read once. */
  public static PatternFile builtinFile() {
    PatternFile f = builtin;
    if (f == null) {
      f = loadBuiltin();
      builtin = f;
    }
    return f;
  }

  private static PatternFile loadBuiltin() {
    try (InputStream in = PatternLibrary.class.getResourceAsStream(BUILTIN_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("missing classpath resource " + BUILTIN_RESOURCE);
      }
      return PatternFiles.read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The patterns in effect for a file: the built-in pack when on, then the file's own. */
  public static List<PatternDef> effective(PatternFile file) {
    Set<String> own = new HashSet<>();
    for (PatternDef d : file.patterns()) {
      own.add(d.name());
    }
    List<PatternDef> out = new ArrayList<>();
    if (file.builtinPack()) {
      for (PatternDef d : builtinFile().patterns()) {
        if (!own.contains(d.name())) {
          out.add(d);
        }
      }
    }
    out.addAll(file.patterns());
    return out;
  }

  /**
   * Compiles the effective patterns of a file in its match mode.
   *
   * @throws PatternException with every error when a pattern does not compile
   */
  public static PatternSet compile(PatternFile file) {
    return PatternCompiler.compile(effective(file), file.matchMode());
  }
}
