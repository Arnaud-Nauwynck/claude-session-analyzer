package ccsa.server.api;

import ccsa.core.capture.CaptureReader;
import ccsa.core.context.ExtractContext;
import ccsa.core.digest.DigestRenderer;
import ccsa.core.session.Session;
import ccsa.store.Database;
import ccsa.store.FileRuleStore;
import java.io.IOException;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** The fact digest (E14) of one session, classified as the index runs classify it. */
@Service
class DigestService {

  private final Database db;
  private final TranscriptService transcripts;
  private final ServerExtractContext contexts;

  DigestService(Database db, TranscriptService transcripts, ServerExtractContext contexts) {
    this.db = db;
    this.transcripts = transcripts;
    this.contexts = contexts;
  }

  /** The digest, secrets not yet masked; empty when the files of the session cannot be read. */
  Optional<String> render(String sessionId, DigestRenderer.Format format) throws IOException {
    Optional<Session> session = transcripts.session(sessionId);
    if (session.isEmpty()) {
      return Optional.empty();
    }
    ExtractContext ctx =
        contexts.create().withCaptures(CaptureReader.directory(db.home().resolve("capture")));
    // Same rules as the index runs and the Files screens: the enabled stored file rules too.
    ctx = FileRuleStore.withStoredRules(db, ctx);
    return Optional.of(DigestRenderer.render(session.get(), ctx, format));
  }
}
