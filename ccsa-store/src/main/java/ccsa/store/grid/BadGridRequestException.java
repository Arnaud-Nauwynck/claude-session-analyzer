package ccsa.store.grid;

/**
 * A grid request that cannot be translated: unknown column, unsupported filter, bad paging or a
 * malformed value. The REST layer maps it to HTTP 400 (Problem Details).
 */
public final class BadGridRequestException extends IllegalArgumentException {

  private static final long serialVersionUID = 1L;

  public BadGridRequestException(String message) {
    super(message);
  }
}
