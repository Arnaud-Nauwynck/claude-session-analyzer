package ccsa.server.api;

import ccsa.core.secondary.PromptHistoryReader;
import ccsa.core.secondary.PromptHistoryReader.Prompt;
import ccsa.server.config.CcsaProperties;
import ccsa.server.redact.RedactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The prompt history across projects ({@code history.jsonl}), read on demand. */
@RestController
@RequestMapping("/api/v1/history")
@Tag(name = "history")
public class PromptHistoryController {

  /** Largest number of prompts a client may ask for. */
  public static final int MAX_PROMPTS = 1000;

  private final RedactionService redaction;
  private final CcsaProperties props;

  public PromptHistoryController(RedactionService redaction, CcsaProperties props) {
    this.redaction = redaction;
    this.props = props;
  }

  @GetMapping("/prompts")
  @Operation(
      operationId = "getPromptHistory",
      summary = "Newest prompts of history.jsonl, optionally of one directory or containing q")
  public ResponseEntity<List<Prompt>> prompts(
      @RequestParam(name = "q", required = false) String q,
      @RequestParam(name = "project", required = false) String project,
      @RequestParam(name = "limit", defaultValue = "100") int limit) {
    if (limit < 1 || limit > MAX_PROMPTS) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_PROMPTS);
    }
    List<Prompt> prompts;
    try {
      prompts =
          PromptHistoryReader.read(props.claudeConfigDir(), project, q, limit, redaction::apply);
    } catch (IOException e) {
      throw new IllegalStateException("cannot read history.jsonl", e);
    }
    return ResponseEntity.ok()
        .header(SessionController.REDACTION_HEADER, redaction.enabled() ? "enabled" : "disabled")
        .body(prompts);
  }
}
