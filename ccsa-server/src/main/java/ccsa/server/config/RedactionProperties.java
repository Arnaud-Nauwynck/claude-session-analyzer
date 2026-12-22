package ccsa.server.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Secret redaction on display and export, under the {@code ccsa.redaction} prefix.
 *
 * @param enabled whether the built-in secret pack and the extra patterns are applied; on by default
 * @param extraPatterns extra regular expressions whose matches are masked too; null means none
 * @param disabledRules names of built-in rules to switch off (see {@code SecretRules}); null means
 *     none. Unknown names are ignored.
 */
@ConfigurationProperties(prefix = "ccsa.redaction")
public record RedactionProperties(
    @DefaultValue("true") boolean enabled,
    List<String> extraPatterns,
    List<String> disabledRules) {}
