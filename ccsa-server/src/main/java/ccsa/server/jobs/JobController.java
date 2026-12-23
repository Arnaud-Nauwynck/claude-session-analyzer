package ccsa.server.jobs;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Job state and its progress stream. */
@RestController
@RequestMapping("/api/v1/jobs")
@Tag(name = "jobs")
public class JobController {

  private final JobService jobs;

  public JobController(JobService jobs) {
    this.jobs = jobs;
  }

  @GetMapping
  @Operation(operationId = "getActiveJobs", summary = "The queued and running jobs")
  public List<Job> active() {
    return jobs.active();
  }

  @GetMapping("/{id}")
  @Operation(operationId = "getJob", summary = "The state and progress of a job")
  public Job get(@PathVariable("id") long id) {
    return jobs.find(id)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no job " + id));
  }

  @GetMapping(path = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Operation(
      operationId = "streamJobEvents",
      summary = "Server-sent events: one 'job' event per state or progress change")
  public SseEmitter events(@PathVariable("id") long id) {
    if (jobs.find(id).isEmpty()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no job " + id);
    }
    return jobs.subscribe(id);
  }
}
