package ccsa.core.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepoRootTest {

  @TempDir Path tmp;

  @Test
  void findsNearestGitAboveNestedCwd() throws Exception {
    Path repo = Files.createDirectories(tmp.resolve("repo"));
    Files.createDirectories(repo.resolve(".git"));
    Path nested = Files.createDirectories(repo.resolve("a/b/c"));

    String root = new FileSystemRepoRootResolver().repoRoot(nested.toString());
    assertThat(root).isEqualTo(repo.toString().replace('\\', '/'));
  }

  @Test
  void gitFileAsInWorktreeCountsAsRepo() throws Exception {
    Path wt = Files.createDirectories(tmp.resolve("wt"));
    Files.writeString(wt.resolve(".git"), "gitdir: /elsewhere\n");
    Path sub = Files.createDirectories(wt.resolve("sub"));

    assertThat(new FileSystemRepoRootResolver().repoRoot(sub.toString()))
        .isEqualTo(wt.toString().replace('\\', '/'));
  }

  @Test
  void nonRepoCwdIsItsOwnRoot() throws Exception {
    Path plain = Files.createDirectories(tmp.resolve("plain/x"));
    // The temp dir has no .git above it, so the cwd itself is the root (documented behaviour).
    String root = new FileSystemRepoRootResolver().repoRoot(plain.toString());
    assertThat(root).isEqualTo(plain.toString().replace('\\', '/'));
  }

  @Test
  void cachingResolvesOncePerCwd() {
    AtomicInteger calls = new AtomicInteger();
    RepoRootResolver counting =
        cwd -> {
          calls.incrementAndGet();
          return "/root-of-" + cwd;
        };
    CachingRepoRootResolver cache = new CachingRepoRootResolver(counting);
    assertThat(cache.repoRoot("/a")).isEqualTo("/root-of-/a");
    assertThat(cache.repoRoot("/a")).isEqualTo("/root-of-/a");
    assertThat(cache.repoRoot("/b")).isEqualTo("/root-of-/b");
    assertThat(calls.get()).isEqualTo(2);
  }

  @Test
  void contextUsesFixedClockAndNormalizesWithSessionRepoRoot() {
    Clock fixed = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    RepoRootResolver stub = cwd -> "/home/u/proj";
    ExtractContext ctx = ExtractContext.of("/home/u", "/home/u/.claude", stub, fixed);

    assertThat(ctx.clock().instant()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    assertThat(ctx.settings().includeThinking()).isFalse();
    assertThat(ctx.settings().redact()).isFalse();
    assertThat(ctx.patterns().patterns()).isEmpty();

    NormalizedPath p = ctx.normalizePath("../x.md", "/home/u/proj/src", null, "/home/u/proj/src");
    assertThat(p.absolute()).isEqualTo("/home/u/proj/x.md");
    assertThat(p.repoRelative()).isEqualTo("x.md");
  }
}
