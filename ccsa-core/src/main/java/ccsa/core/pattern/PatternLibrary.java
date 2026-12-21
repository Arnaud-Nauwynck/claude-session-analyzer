package ccsa.core.pattern;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The built-in pattern pack, and the effective pattern set of a user file: the pack (unless the
 * file turns it off) with the file's own patterns, where a same-named pattern replaces the built-in
 * one.
 */
public final class PatternLibrary {

  /** Classpath location of the built-in pack. */
  public static final String BUILTIN_RESOURCE = "/ccsa/builtin-patterns.yaml";

  /** Prefix of every MCP tool name: {@code mcp__<server>__<tool>}. */
  private static final String MCP_PREFIX = "mcp__";

  /** A server name that is safe to put unescaped in a tool glob. */
  private static final Pattern SERVER_NAME = Pattern.compile("[A-Za-z0-9_-]+");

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
    return compile(file, List.of());
  }

  /**
   * Compiles the effective patterns of a file, plus one pattern per MCP server seen in {@code
   * seenToolNames}; see {@link #mcpServerPatterns}.
   *
   * @throws PatternException with every error when a pattern does not compile
   */
  public static PatternSet compile(PatternFile file, Collection<String> seenToolNames) {
    List<PatternDef> defs = new ArrayList<>(effective(file));
    Set<String> taken = new HashSet<>();
    for (PatternDef d : defs) {
      taken.add(d.name());
    }
    defs.addAll(mcpServerPatterns(seenToolNames, taken));
    return PatternCompiler.compile(defs, file.matchMode());
  }

  /**
   * One pattern per MCP server prefix {@code mcp__<server>__} found in the tool names, named
   * {@code mcp-<server>}, in group {@code mcp}. Priority 5 puts it ahead of the generic {@code
   * mcp-any} (priority 0) in first-match mode. A generated name already in {@code taken} is
   * skipped, so the generic pattern still covers that server. Names that are not a plain server
   * identifier ({@code [A-Za-z0-9_-]+}) are ignored. Output is sorted by server name.
   */
  public static List<PatternDef> mcpServerPatterns(
      Collection<String> toolNames, Collection<String> taken) {
    Set<String> servers = new TreeSet<>();
    for (String tool : toolNames) {
      if (tool == null || !tool.startsWith(MCP_PREFIX)) {
        continue;
      }
      String rest = tool.substring(MCP_PREFIX.length());
      int end = rest.indexOf("__");
      if (end <= 0) {
        continue;
      }
      String server = rest.substring(0, end);
      if (SERVER_NAME.matcher(server).matches()) {
        servers.add(server);
      }
    }
    Set<String> used = new HashSet<>(taken);
    List<PatternDef> out = new ArrayList<>();
    for (String server : servers) {
      String name = "mcp-" + server;
      if (!used.add(name)) {
        continue;
      }
      out.add(
          new PatternDef(
              name,
              "mcp",
              "*",
              Syntax.RULE,
              MCP_PREFIX + server + "__*(*)",
              null,
              ResultFilter.ANY,
              5,
              true,
              1));
    }
    return out;
  }
}
