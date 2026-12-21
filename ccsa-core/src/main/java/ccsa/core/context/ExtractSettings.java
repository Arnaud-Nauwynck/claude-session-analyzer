package ccsa.core.context;

/**
 * Per-run switches for extractors.
 *
 * @param includeThinking whether thinking block text is emitted; blocks are always counted
 * @param redact whether secrets are masked in output; off in core, applied by the outer layers
 */
public record ExtractSettings(boolean includeThinking, boolean redact) {

  /** Thinking hidden, redaction off. */
  public static final ExtractSettings DEFAULTS = new ExtractSettings(false, false);
}
