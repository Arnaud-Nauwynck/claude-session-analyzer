package ccsa.fixtures.redact;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Command-line entry point of the {@code redact} tool.
 *
 * <pre>
 * java ccsa.fixtures.redact.RedactMain --out DIR [--home FROM=TO]... [--replace FROM=TO]... FILE...
 * </pre>
 *
 * <ul>
 *   <li>{@code --out DIR}: where the redacted copies are written (file name is redacted too).
 *   <li>{@code --home /home/alice=/home/user}: rewrites a home directory and its encoded project
 *       directory name ({@code -home-alice} to {@code -home-user}).
 *   <li>{@code --replace FROM=TO}: literal replacement, for company, project or host names.
 * </ul>
 *
 * <p>The same secret gets the same placeholder across all input files of one run. Counts per rule
 * are printed to standard output.
 */
public final class RedactMain {

  private static final String USAGE =
      "usage: RedactMain --out DIR [--home FROM=TO]... [--replace FROM=TO]... FILE...";

  private RedactMain() {}

  public static void main(String[] args) throws IOException {
    System.exit(run(args, System.out, System.err));
  }

  /** Runs the tool and returns the process exit code. */
  static int run(String[] args, PrintStream out, PrintStream err) throws IOException {
    Path outDir = null;
    Map<String, String> paths = new LinkedHashMap<>();
    Map<String, String> literals = new LinkedHashMap<>();
    List<Path> inputs = new ArrayList<>();
    try {
      for (int i = 0; i < args.length; i++) {
        switch (args[i]) {
          case "--out" -> outDir = Path.of(requireValue(args, ++i, "--out"));
          case "--home" -> {
            String[] ft = split(requireValue(args, ++i, "--home"));
            paths.putAll(Redactor.homeMapping(ft[0], ft[1]));
          }
          case "--replace" -> {
            String[] ft = split(requireValue(args, ++i, "--replace"));
            literals.put(ft[0], ft[1]);
          }
          default -> inputs.add(Path.of(args[i]));
        }
      }
    } catch (IllegalArgumentException e) {
      err.println(e.getMessage());
      err.println(USAGE);
      return 2;
    }
    if (outDir == null || inputs.isEmpty()) {
      err.println(USAGE);
      return 2;
    }

    Redactor redactor = new Redactor(paths, literals);
    Files.createDirectories(outDir);
    Set<String> writtenNames = new HashSet<>();
    for (Path input : inputs) {
      String name = redactor.redactText(input.getFileName().toString());
      if (!writtenNames.add(name)) {
        err.println("two inputs would be written as " + name + "; pass them in separate runs");
        return 2;
      }
      String text = Files.readString(input, StandardCharsets.UTF_8);
      // split with -1 keeps a trailing newline (last element is then empty) on re-join
      String[] lines = text.split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        lines[i] = redactor.redactLine(lines[i]);
      }
      Path target = outDir.resolve(name);
      Files.writeString(target, String.join("\n", lines), StandardCharsets.UTF_8);
      out.println(input + " -> " + target);
    }

    out.println("redaction counts:");
    if (redactor.counts().isEmpty()) {
      out.println("  (nothing redacted)");
    }
    redactor.counts().forEach((rule, n) -> out.println("  " + rule + ": " + n));
    return 0;
  }

  private static String requireValue(String[] args, int i, String option) {
    if (i >= args.length) {
      throw new IllegalArgumentException(option + " needs a value");
    }
    return args[i];
  }

  private static String[] split(String fromEqualsTo) {
    int eq = fromEqualsTo.indexOf('=');
    if (eq <= 0) {
      throw new IllegalArgumentException("expected FROM=TO, got: " + fromEqualsTo);
    }
    return new String[] {fromEqualsTo.substring(0, eq), fromEqualsTo.substring(eq + 1)};
  }
}
