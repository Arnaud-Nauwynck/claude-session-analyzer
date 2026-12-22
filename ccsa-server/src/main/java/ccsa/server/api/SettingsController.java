package ccsa.server.api;

import ccsa.server.redact.RedactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The redaction and display settings in force, so the UI can warn when secrets are not masked. */
@RestController
@RequestMapping("/api/v1/settings")
@Tag(name = "settings")
public class SettingsController {

  /**
   * Redaction state.
   *
   * @param enabled whether secrets are masked on display and export
   * @param rules the active rule names, built-in first; empty when disabled
   * @param extraPatterns how many user-configured patterns were added
   */
  public record Redaction(boolean enabled, List<String> rules, int extraPatterns) {}

  /**
   * The settings in force.
   *
   * @param redaction the redaction state
   * @param showThinking whether thinking block text may be shown (opt-in)
   */
  public record Settings(Redaction redaction, boolean showThinking) {}

  private final RedactionService redaction;

  public SettingsController(RedactionService redaction) {
    this.redaction = redaction;
  }

  @GetMapping
  @Operation(operationId = "getSettings", summary = "Redaction and display settings in force")
  public Settings get() {
    return new Settings(
        new Redaction(redaction.enabled(), redaction.ruleNames(), redaction.extraPatternCount()),
        redaction.showThinking());
  }
}
