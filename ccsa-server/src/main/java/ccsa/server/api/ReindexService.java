package ccsa.server.api;

import ccsa.core.extract.ExtractorRegistry;
import ccsa.server.config.CcsaProperties;
import ccsa.server.jobs.Job;
import ccsa.server.jobs.JobService;
import ccsa.store.Archive;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.io.IOException;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The "Re-index now" job: the incremental index of {@code ccsa index}, run in the server. Only one
 * runs at a time. It reads the Claude config directory and writes only under the ccsa home.
 */
@Service
public class ReindexService {

  static final String JOB_KIND = "reindex";

  private static final Logger LOG = LoggerFactory.getLogger(ReindexService.class);

  private final Database db;
  private final JobService jobs;
  private final CcsaProperties props;
  private final ServerExtractContext contexts;

  ReindexService(
      Database db, JobService jobs, CcsaProperties props, ServerExtractContext contexts) {
    this.db = db;
    this.jobs = jobs;
    this.props = props;
    this.contexts = contexts;
  }

  /** Starts a re-index, or returns the one already queued or running. */
  public synchronized Job start() {
    return jobs.active().stream()
        .filter(job -> JOB_KIND.equals(job.kind()))
        .findFirst()
        .orElseGet(() -> jobs.submit(JOB_KIND, this::index));
  }

  private void index(JobService.Progress progress) throws IOException {
    Path config = props.claudeConfigDir();
    Indexer indexer =
        new Indexer(
            db,
            ExtractorRegistry.load(),
            contexts.create(),
            Runtime.getRuntime().availableProcessors(),
            new Archive(props.homeDir().resolve("archive")));
    Indexer.Report report =
        indexer.index(config, false, line -> LOG.debug("{}", line), progress::update);
    if (report.sessionsFailed() > 0) {
      throw new IllegalStateException(
          report.sessionsFailed() + " sessions could not be indexed: " + report.errors().get(0));
    }
  }
}
