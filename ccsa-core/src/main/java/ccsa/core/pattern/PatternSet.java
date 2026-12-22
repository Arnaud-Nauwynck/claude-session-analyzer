package ccsa.core.pattern;

import ccsa.core.session.ToolCall;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compiled, immutable patterns in one match mode. Patterns are kept in priority order (higher
 * first, then by name); for each tool name the patterns that can apply are computed once and
 * reused, so classifying a call only tests the patterns that name its tool.
 */
public final class PatternSet implements PatternMatcher {

  /** No patterns: every call is unclassified. */
  public static final PatternSet EMPTY = new PatternSet(List.of(), List.of(), MatchMode.FIRST);

  private static final List<PatternId> UNCLASSIFIED_LIST = List.of(PatternId.UNCLASSIFIED);

  private final List<CompiledPattern> patterns;
  private final List<PatternDef> definitions;
  private final MatchMode mode;
  private final Map<String, List<CompiledPattern>> byTool = new ConcurrentHashMap<>();

  PatternSet(List<CompiledPattern> patterns, List<PatternDef> definitions, MatchMode mode) {
    this.patterns = List.copyOf(patterns);
    this.definitions = List.copyOf(definitions);
    this.mode = mode;
  }

  /** The enabled definitions compiled into this set, in the order they were given. */
  public List<PatternDef> definitions() {
    return definitions;
  }

  /** The match mode. */
  public MatchMode mode() {
    return mode;
  }

  /** The pattern names in match order. */
  public List<String> names() {
    List<String> out = new ArrayList<>(patterns.size());
    for (CompiledPattern p : patterns) {
      out.add(p.id().name());
    }
    return List.copyOf(out);
  }

  /** Whether any pattern of the set names this tool. */
  public boolean appliesTo(String tool) {
    return tool != null && patterns.stream().anyMatch(p -> p.appliesTo(tool));
  }

  @Override
  public List<PatternId> match(ToolCall call) {
    String tool = call.name();
    if (tool == null || patterns.isEmpty()) {
      return UNCLASSIFIED_LIST;
    }
    List<CompiledPattern> applicable =
        byTool.computeIfAbsent(tool, t -> patterns.stream().filter(p -> p.appliesTo(t)).toList());
    List<PatternId> out = null;
    for (CompiledPattern p : applicable) {
      if (p.resultFilter().accepts(call.status()) && p.test().test(call)) {
        if (mode == MatchMode.FIRST) {
          return List.of(p.id());
        }
        if (out == null) {
          out = new ArrayList<>();
        }
        out.add(p.id());
      }
    }
    return out == null ? UNCLASSIFIED_LIST : List.copyOf(out);
  }
}
