package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;

/** Token counts of one API message. Missing fields are zero. */
public record TokenUsage(long input, long output, long cacheRead, long cacheCreation) {

  /** All counts zero. */
  public static final TokenUsage ZERO = new TokenUsage(0, 0, 0, 0);

  /** Reads {@code message.usage}; a missing or null node gives {@link #ZERO}. */
  public static TokenUsage from(JsonNode usage) {
    if (usage == null || !usage.isObject()) {
      return ZERO;
    }
    return new TokenUsage(
        usage.path("input_tokens").asLong(0),
        usage.path("output_tokens").asLong(0),
        usage.path("cache_read_input_tokens").asLong(0),
        usage.path("cache_creation_input_tokens").asLong(0));
  }
}
