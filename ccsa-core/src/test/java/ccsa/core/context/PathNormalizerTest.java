package ccsa.core.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.context.NormalizedPath.Root;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PathNormalizerTest {

  // Linux layout: home /home/u, Claude config /home/u/.claude, repo /home/u/proj.
  private static final PathNormalizer LINUX = new PathNormalizer("/home/u", "~/.claude");
  private static final String CWD = "/home/u/proj/src";
  private static final String REPO = "/home/u/proj";

  private static NormalizedPath linux(String raw) {
    return LINUX.normalize(raw, CWD, null, REPO);
  }

  @ParameterizedTest(name = "[{index}] {0} -> {1} ({2})")
  @CsvSource({
    // relative and parent-relative paths resolve against the tool cwd, then go repo-relative
    "a.txt,               /home/u/proj/src/a.txt,      src/a.txt",
    "./b/../c.txt,        /home/u/proj/src/c.txt,      src/c.txt",
    "../lib/x.java,       /home/u/proj/lib/x.java,     lib/x.java",
    "src/dir/,            /home/u/proj/src/src/dir,    src/src/dir",
    // absolute paths keep their value
    "/home/u/proj/README.md, /home/u/proj/README.md,   README.md",
    "/home/u/proj,        /home/u/proj,                .",
    // ~ expansion
    "~/proj/x.md,         /home/u/proj/x.md,           x.md",
    // outside the repo -> (external)
    "/etc/hosts,          /etc/hosts,                  (external)/etc/hosts",
    "~/other/file,        /home/u/other/file,          (external)/home/u/other/file",
    // Claude config dir -> (claude)
    "~/.claude/projects/p.jsonl, /home/u/.claude/projects/p.jsonl, (claude)/projects/p.jsonl",
    "/home/u/.claude,     /home/u/.claude,             (claude)",
    // a path with spaces is not altered
    "my file.txt,         /home/u/proj/src/my file.txt, src/my file.txt"
  })
  void linuxPaths(String raw, String absolute, String repoRelative) {
    NormalizedPath p = linux(raw.trim());
    assertThat(p.absolute()).isEqualTo(absolute.trim());
    assertThat(p.repoRelative()).isEqualTo(repoRelative.trim());
  }

  @Test
  void rootClassification() {
    assertThat(linux("a.txt").root()).isEqualTo(Root.REPO);
    assertThat(linux("/etc/hosts").root()).isEqualTo(Root.EXTERNAL);
    assertThat(linux("~/.claude/x").root()).isEqualTo(Root.CLAUDE);
  }

  @Test
  void windowsAndWslSpellingsOfOneFileAreEqual() {
    PathNormalizer win = new PathNormalizer("/mnt/c/Users/u", "/mnt/c/Users/u/.claude");
    String repo = "/mnt/c/proj";
    NormalizedPath fromWindows = win.normalize("C:\\proj\\src\\a.txt", "/mnt/c/proj", null, repo);
    NormalizedPath fromWsl = win.normalize("/mnt/c/proj/src/a.txt", "/mnt/c/proj", null, repo);

    assertThat(fromWindows.absolute()).isEqualTo("/mnt/c/proj/src/a.txt");
    assertThat(fromWindows).isEqualTo(fromWsl);
    assertThat(fromWindows.repoRelative()).isEqualTo("src/a.txt");
  }

  @Test
  void windowsDriveWithForwardSlashesAndParentSegments() {
    NormalizedPath p =
        new PathNormalizer(null, null)
            .normalize("D:/work/../work/x.md", "/mnt/d/work", null, "/mnt/d/work");
    assertThat(p.absolute()).isEqualTo("/mnt/d/work/x.md");
    assertThat(p.repoRelative()).isEqualTo("x.md");
  }

  @Test
  void wslPathWithDotDotCollapses() {
    NormalizedPath p =
        new PathNormalizer(null, null).normalize("/mnt/c/proj/sub/../a", "/", null, "/mnt/c/proj");
    assertThat(p.absolute()).isEqualTo("/mnt/c/proj/a");
    assertThat(p.repoRelative()).isEqualTo("a");
  }

  @Test
  void dotDotNeverGoesAboveFilesystemRoot() {
    NormalizedPath p = new PathNormalizer(null, null).normalize("../../x", "/", null, "/nope");
    assertThat(p.absolute()).isEqualTo("/x");
    assertThat(p.root()).isEqualTo(Root.EXTERNAL);
  }

  @Test
  void cdBaseChangesTheDirectoryRelativePathsResolveAgainst() {
    NormalizedPath p = LINUX.normalize("x.txt", CWD, "../other", REPO);
    assertThat(p.absolute()).isEqualTo("/home/u/proj/other/x.txt");
    assertThat(p.repoRelative()).isEqualTo("other/x.txt");
  }

  @Test
  void nonRepoCwdUsesCwdAsRootAndStillNormalizes() {
    // Caller passes the cwd as the repo root when no .git exists (see FileSystemRepoRootResolver).
    NormalizedPath p = LINUX.normalize("./a/../b.txt", "/tmp/scratch", null, "/tmp/scratch");
    assertThat(p.absolute()).isEqualTo("/tmp/scratch/b.txt");
    assertThat(p.repoRelative()).isEqualTo("b.txt");
  }

  @Test
  void tildeStaysLiteralWithoutHome() {
    NormalizedPath p = new PathNormalizer(null, null).normalize("~/x", "/a", null, "/a");
    assertThat(p.absolute()).isEqualTo("/a/~/x");
  }

  @Test
  void blankPathIsRejected() {
    assertThatThrownBy(() -> linux("  ")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void relativeConfigDirIsRejected() {
    assertThatThrownBy(() -> new PathNormalizer("/home/u", "relative/.claude"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
