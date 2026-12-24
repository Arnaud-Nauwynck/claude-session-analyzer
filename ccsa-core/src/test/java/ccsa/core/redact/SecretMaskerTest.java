package ccsa.core.redact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.fixtures.redact.Redactor;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecretMaskerTest {

  private static final String FAKE_KEY = "sk-ant-api03-FAKEFAKEFAKEFAKEFAKE0123456789";

  @Test
  void anthropicKeyInPromptIsMasked() {
    String out = SecretMasker.withExtraPatterns(List.of()).mask("please use " + FAKE_KEY + " now");

    assertThat(out).isEqualTo("please use <REDACTED:token> now");
    assertThat(out).doesNotContain("FAKEFAKE");
  }

  @Test
  void envSecretKeepsItsNameAndMasksOnlyTheValue() {
    String out = SecretMasker.withExtraPatterns(List.of()).mask("export API_TOKEN=abc123xyz");

    assertThat(out).isEqualTo("export API_TOKEN=<REDACTED:env>");
  }

  @Test
  void matchCountsArePerRuleAndOnlyCountReplacements() {
    SecretMasker masker = SecretMasker.withExtraPatterns(List.of("acme-[0-9]{4}"));
    java.util.Map<String, Integer> counts = new java.util.HashMap<>();

    masker.mask("a " + FAKE_KEY + " b " + FAKE_KEY + " acme-4242", counts);

    assertThat(counts).containsEntry("anthropic-key", 2).containsEntry("custom-1", 1);
    java.util.Map<String, Integer> before = new java.util.HashMap<>(counts);
    masker.mask("nothing secret here", counts);
    assertThat(counts).isEqualTo(before);
  }

  @Test
  void nullAndPlainTextAreUnchanged() {
    SecretMasker masker = SecretMasker.withExtraPatterns(List.of());

    assertThat(masker.mask(null)).isNull();
    assertThat(masker.mask("")).isEmpty();
    assertThat(masker.mask("nothing secret here")).isEqualTo("nothing secret here");
  }

  @Test
  void extraPatternsAreAppliedAfterTheBuiltInPack() {
    SecretMasker masker = SecretMasker.withExtraPatterns(List.of("acme-[0-9]{4}"));

    assertThat(masker.mask("ticket acme-4242 done")).isEqualTo("ticket <REDACTED:custom> done");
  }

  @Test
  void invalidExtraPatternFailsWithItsIndex() {
    assertThatThrownBy(() -> SecretRules.customRules(List.of("ok", "(unclosed")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("#2");
  }

  private static String mask(String text) {
    return SecretMasker.withExtraPatterns(List.of()).mask(text);
  }

  @Test
  void gcpServiceAccountPrivateKeyFieldIsMasked() {
    String json =
        "{\"type\": \"service_account\", \"private_key\": \"-----BEGIN PRIVATE KEY-----\\nMIIE\\n-----END PRIVATE KEY-----\\n\", \"client_email\": \"x@y.iam.gserviceaccount.com\"}";

    String out = mask(json);

    assertThat(out).doesNotContain("MIIE").contains("\"private_key\": \"<REDACTED:key>\"");
  }

  @Test
  void gcpPrivateKeyFieldWithoutPemHeaderIsMasked() {
    assertThat(mask("\"private_key\": \"abc123def456\""))
        .isEqualTo("\"private_key\": \"<REDACTED:key>\"");
    assertThat(mask("\"private_key_id\": \"abc\"")).isEqualTo("\"private_key_id\": \"abc\"");
  }

  @Test
  void azureConnectionStringKeyIsMaskedAndEndpointKept() {
    String cs =
        "DefaultEndpointsProtocol=https;AccountName=acme;AccountKey=abcdEFGH1234abcdEFGH1234==;EndpointSuffix=core.windows.net";

    assertThat(mask(cs))
        .isEqualTo(
            "DefaultEndpointsProtocol=https;AccountName=acme;AccountKey=<REDACTED:token>;EndpointSuffix=core.windows.net");
    // Too short for the Azure rule; the generic env-secret rule still masks the value.
    assertThat(mask("AccountKey=short")).isEqualTo("AccountKey=<REDACTED:env>");
  }

  @Test
  void stripeSecretKeyIsMaskedButPublishableKeyIsKept() {
    assertThat(mask("charge with sk_live_4eC39HqLyjWDarjtT1zdp7dc"))
        .isEqualTo("charge with <REDACTED:token>");
    assertThat(mask("rk_test_4eC39HqLyjWDarjtT1zdp7dc")).isEqualTo("<REDACTED:token>");
    assertThat(mask("sk_live_abc")).isEqualTo("sk_live_abc");
  }

  @Test
  void npmAndPypiTokensAreMasked() {
    String npm = "npm_" + "a".repeat(36);
    String pypi = "pypi-AgEIcHlwaS5vcmc" + "b".repeat(60);

    assertThat(mask(npm)).isEqualTo("<REDACTED:token>");
    assertThat(mask(pypi)).isEqualTo("<REDACTED:token>");
    assertThat(mask("npm_short")).isEqualTo("npm_short");
  }

  @Test
  void databaseUrlPasswordIsMaskedAndUserAndHostKept() {
    assertThat(mask("postgres://app:s3cretPw@db.internal:5432/ccsa"))
        .isEqualTo("postgres://app:<REDACTED:credential>@db.internal:5432/ccsa");
    assertThat(mask("jdbc:mysql://root:hunter@localhost/x"))
        .isEqualTo("jdbc:mysql://root:<REDACTED:credential>@localhost/x");
    // No password after the user name: nothing to mask (the email rule applies to the user part).
    assertThat(mask("https://example.com:8443/path")).isEqualTo("https://example.com:8443/path");
  }

  @Test
  void highEntropySecretNeedsMixedLettersAndDigits() {
    String value = "q8Zt3LmP0vXc7RwN2sKd9EaB";

    assertThat(mask("{\"api_key\": \"" + value + "\"}"))
        .isEqualTo("{\"api_key\": \"<REDACTED:secret>\"}");
    // Long plain identifier with no digits is not a secret.
    assertThat(mask("\"token\": \"abcdefghijklmnopqrstuvwxyz\""))
        .isEqualTo("\"token\": \"abcdefghijklmnopqrstuvwxyz\"");
  }

  @Test
  void everySlackTokenKindIsMasked() {
    for (String prefix : List.of("xoxa", "xoxb", "xoxe", "xoxo", "xoxp", "xoxr", "xoxs", "xapp")) {
      assertThat(mask("t " + prefix + "-1234567890-abcdef t")).isEqualTo("t <REDACTED:token> t");
    }
    assertThat(mask("xoxz-1234567890-abcdef")).isEqualTo("xoxz-1234567890-abcdef");
    assertThat(mask("xapp-short")).isEqualTo("xapp-short");
  }

  @Test
  void temporaryAwsAccessKeyIsMasked() {
    assertThat(mask("id ASIAABCDEFGHIJKLMNOP end")).isEqualTo("id <REDACTED:token> end");
    assertThat(mask("ASIA is a continent")).isEqualTo("ASIA is a continent");
    assertThat(mask("ABIAABCDEFGHIJKLMNOP")).isEqualTo("ABIAABCDEFGHIJKLMNOP");
  }

  @Test
  void quotedEnvSecretsAreMasked() {
    assertThat(mask("export DB_PASSWORD=\"hunter2 and more\""))
        .isEqualTo("export DB_PASSWORD=\"<REDACTED:env>\"");
    assertThat(mask("API_TOKEN='abc123xyz'")).isEqualTo("API_TOKEN='<REDACTED:env>'");
    // As found in the raw JSON of a transcript line.
    assertThat(mask("{\"command\":\"API_KEY=\\\"abc123xyz\\\" run\"}"))
        .isEqualTo("{\"command\":\"API_KEY=\\\"<REDACTED:env>\\\" run\"}");
    // Not secrets: a variable reference, an empty value, a lower case markup attribute.
    assertThat(mask("API_TOKEN=\"$OTHER_TOKEN\"")).isEqualTo("API_TOKEN=\"$OTHER_TOKEN\"");
    assertThat(mask("API_TOKEN=\"\"")).isEqualTo("API_TOKEN=\"\"");
    assertThat(mask("<input key=\"userName\">")).isEqualTo("<input key=\"userName\">");
  }

  @Test
  void extraPatternsCannotBacktrack() {
    SecretMasker masker = SecretMasker.withExtraPatterns(List.of("(a+)+$"));

    assertThat(masker.mask("a".repeat(10_000) + "b")).endsWith("b");
    // RE2 has no lookahead.
    assertThatThrownBy(() -> SecretRules.customRules(List.of("a(?=b)")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("RE2");
  }

  @Test
  void disabledBuiltInRuleIsNotApplied() {
    SecretMasker masker =
        SecretMasker.withOptions(List.of(), java.util.Set.of("anthropic-key", "sk-key"));

    assertThat(masker.mask(FAKE_KEY)).isEqualTo(FAKE_KEY);
    assertThat(masker.rules())
        .extracting(SecretRules.Rule::name)
        .doesNotContain("anthropic-key", "sk-key");
  }

  @Test
  void corePackMatchesTheFixtureRedactionPack() {
    // The fixture tool cannot depend on ccsa-core (cycle through the test-jar), so the two packs
    // are kept equal by this test.
    assertThat(SecretRules.RULES).hasSameSizeAs(Redactor.RULES);
    for (int i = 0; i < Redactor.RULES.size(); i++) {
      Redactor.Rule expected = Redactor.RULES.get(i);
      SecretRules.Rule actual = SecretRules.RULES.get(i);
      assertThat(actual.name()).isEqualTo(expected.name());
      assertThat(actual.pattern().pattern()).isEqualTo(expected.pattern().pattern());
      assertThat(actual.group()).isEqualTo(expected.group());
      assertThat(actual.kind()).isEqualTo(expected.kind());
    }
  }
}
