package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DbPredecessorResolverTest {

  private static final String SESSION_ID = "pred-1";

  /** A small session whose entries carry the uuids u1, a1, u2, a2. */
  private static final String JSONL =
      """
      {"type":"user","uuid":"u1","sessionId":"pred-1","cwd":"/work/demo","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"hello"}}
      {"type":"assistant","uuid":"a1","parentUuid":"u1","sessionId":"pred-1","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"msg_1","model":"claude-test","content":[{"type":"text","text":"hi"}],"usage":{"input_tokens":10,"output_tokens":5}}}
      {"type":"user","uuid":"u2","parentUuid":"a1","sessionId":"pred-1","timestamp":"2026-01-01T10:00:02Z","version":"2.0.1","message":{"role":"user","content":"again"}}
      {"type":"assistant","uuid":"a2","parentUuid":"u2","sessionId":"pred-1","timestamp":"2026-01-01T10:00:03Z","version":"2.0.1","message":{"role":"assistant","id":"msg_2","model":"claude-test","content":[{"type":"text","text":"ok"}],"usage":{"input_tokens":12,"output_tokens":7}}}
      """;

  @TempDir Path dir;

  private static ExtractContext context() {
    return ExtractContext.of(
        "/home/nobody",
        "/home/nobody/.claude",
        new FileSystemRepoRootResolver(),
        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  }

  private Session session() throws IOException {
    Path file = dir.resolve(SESSION_ID + ".jsonl");
    Files.writeString(file, JSONL);
    return SessionAssembler.assemble(SESSION_ID, List.of(SourceFile.read(file)));
  }

  @Test
  void resolvesAnIngestedUuidToItsOwningSession() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      new IngestWriter(db).ingest(session(), ExtractorRegistry.load(), context(), List.of());

      DbPredecessorResolver resolver = new DbPredecessorResolver(db, "successor");

      assertThat(resolver.sessionIdOf("u1")).isEqualTo(SESSION_ID);
      assertThat(resolver.sessionIdOf("a2")).isEqualTo(SESSION_ID);
    }
  }

  @Test
  void theCurrentSessionIsExcludedFromTheLookup() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      new IngestWriter(db).ingest(session(), ExtractorRegistry.load(), context(), List.of());

      assertThat(new DbPredecessorResolver(db, SESSION_ID).sessionIdOf("u1")).isNull();
    }
  }

  @Test
  void unknownAndNullUuidsResolveToNull() throws Exception {
    try (Database db = Database.open(dir.resolve("home"))) {
      new IngestWriter(db).ingest(session(), ExtractorRegistry.load(), context(), List.of());

      DbPredecessorResolver resolver = new DbPredecessorResolver(db, "successor");

      assertThat(resolver.sessionIdOf("no-such-uuid")).isNull();
      assertThat(resolver.sessionIdOf(null)).isNull();
    }
  }

  @Test
  void anEmptyDatabaseResolvesNothing() {
    try (Database db = Database.open(dir.resolve("empty"))) {
      assertThat(new DbPredecessorResolver(db, "successor").sessionIdOf("u1")).isNull();
    }
  }
}
