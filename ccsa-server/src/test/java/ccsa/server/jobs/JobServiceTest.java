package ccsa.server.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JobServiceTest {

  @TempDir Path home;

  private static Job await(JobService jobs, long id) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    Job job = jobs.find(id).orElseThrow();
    while (!job.isTerminal() && System.nanoTime() < deadline) {
      Thread.sleep(10);
      job = jobs.find(id).orElseThrow();
    }
    return job;
  }

  @Test
  void aCompletedEmitterDoesNotFailTheJob() throws Exception {
    try (Database db = Database.open(home)) {
      JobService jobs = new JobService(db, new SimpleMeterRegistry());
      CountDownLatch go = new CountDownLatch(1);
      Job job =
          jobs.submit(
              "test",
              progress -> {
                go.await();
                progress.update(1, 2);
              });
      jobs.subscribe(job.id()).complete();
      go.countDown();

      assertThat(await(jobs, job.id()).state()).isEqualTo(JobState.SUCCEEDED);
    }
  }

  @Test
  void anErrorFailsTheJob() throws Exception {
    try (Database db = Database.open(home)) {
      JobService jobs = new JobService(db, new SimpleMeterRegistry());
      Job job =
          jobs.submit(
              "test",
              progress -> {
                throw new StackOverflowError("too deep");
              });

      Job done = await(jobs, job.id());
      assertThat(done.state()).isEqualTo(JobState.FAILED);
      assertThat(done.error()).contains("too deep");
    }
  }

  @Test
  void jobsLeftByAPreviousProcessAreFailedAtStartup() throws Exception {
    try (Database db = Database.open(home)) {
      CountDownLatch running = new CountDownLatch(1);
      CountDownLatch never = new CountDownLatch(1);
      Job job =
          new JobService(db, new SimpleMeterRegistry())
              .submit(
                  "test",
                  progress -> {
                    running.countDown();
                    never.await();
                  });
      running.await();

      Job after = new JobService(db, new SimpleMeterRegistry()).find(job.id()).orElseThrow();

      assertThat(after.state()).isEqualTo(JobState.FAILED);
      assertThat(after.error()).startsWith("interrupted");
      assertThat(after.finished()).isNotNull();
      never.countDown();
    }
  }
}
