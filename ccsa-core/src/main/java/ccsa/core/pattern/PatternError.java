package ccsa.core.pattern;

/**
 * One problem found while compiling patterns, for the editor.
 *
 * @param pattern the pattern name, or null when the pattern has none
 * @param position the character offset in the expression where the problem is, or -1 when unknown
 * @param message what is wrong
 */
public record PatternError(String pattern, int position, String message) {}
