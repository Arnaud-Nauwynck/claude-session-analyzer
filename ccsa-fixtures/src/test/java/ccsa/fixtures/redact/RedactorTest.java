package ccsa.fixtures.redact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class RedactorTest {

  private static Redactor redactor() {
    return new Redactor(
        Redactor.homeMapping("/home/alice", "/home/user"), Map.of("acme", "client"));
  }

  @Test
  void anthropicKeyIsRedactedAndNegativeIsKept() {
    assertThat(redactor().redactText("key sk-ant-api03-abcdefghij1234"))
        .isEqualTo("key <REDACTED:token:1>");
    assertThat(redactor().redactText("sk-ant-short")).isEqualTo("sk-ant-short");
  }

  @Test
  void genericSkKeyIsRedactedAndShortIsKept() {
    assertThat(redactor().redactText("sk-abcdefghijklmnopqrstuvwx"))
        .isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("sk-short")).isEqualTo("sk-short");
  }

  @Test
  void githubTokensAreRedactedAndShortIsKept() {
    assertThat(redactor().redactText("ghp_abcdefghijklmnopqrstuvwxyz0123456789"))
        .isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("github_pat_11ABCDEFG0123456789_abcdef"))
        .isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("ghp_short")).isEqualTo("ghp_short");
  }

  @Test
  void slackTokenIsRedacted() {
    assertThat(redactor().redactText("xoxb-1234567890-abcdef")).isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("xoxz-1234567890-abcdef")).isEqualTo("xoxz-1234567890-abcdef");
  }

  @Test
  void awsKeyIsRedacted() {
    assertThat(redactor().redactText("AKIAIOSFODNN7EXAMPLE")).isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("AKIA12")).isEqualTo("AKIA12");
  }

  @Test
  void jwtIsRedacted() {
    assertThat(redactor().redactText("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJlMTIz"))
        .isEqualTo("<REDACTED:token:1>");
    assertThat(redactor().redactText("eyJhbGciOi")).isEqualTo("eyJhbGciOi");
  }

  @Test
  void bearerKeepsTheWordAndRedactsTheToken() {
    assertThat(redactor().redactText("Authorization: Bearer abcdefgh12345678"))
        .isEqualTo("Authorization: Bearer <REDACTED:token:1>");
    assertThat(redactor().redactText("Bearer x")).isEqualTo("Bearer x");
  }

  @Test
  void privateKeyBlockIsRedactedAcrossLines() {
    String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA\n-----END RSA PRIVATE KEY-----";
    assertThat(redactor().redactText("before " + pem + " after"))
        .isEqualTo("before <REDACTED:key:1> after");
    assertThat(redactor().redactText("-----BEGIN PUBLIC KEY-----"))
        .isEqualTo("-----BEGIN PUBLIC KEY-----");
  }

  @Test
  void envSecretKeepsTheNameAndRedactsTheValue() {
    assertThat(redactor().redactText("ANTHROPIC_API_KEY=abc123xyz rest"))
        .isEqualTo("ANTHROPIC_API_KEY=<REDACTED:env:1> rest");
    assertThat(redactor().redactText("DB_PASSWORD=hunter2"))
        .isEqualTo("DB_PASSWORD=<REDACTED:env:1>");
  }

  @Test
  void envWithoutSensitiveNameIsKept() {
    assertThat(redactor().redactText("PATH=/usr/bin:/bin")).isEqualTo("PATH=/usr/bin:/bin");
  }

  @Test
  void emailIsRedactedAndTextWithoutAtIsKept() {
    assertThat(redactor().redactText("mail alice@example.com now"))
        .isEqualTo("mail <REDACTED:email:1> now");
    assertThat(redactor().redactText("no address here")).isEqualTo("no address here");
  }

  @Test
  void homeDirectoryAndEncodedProjectDirAreRewritten() {
    assertThat(redactor().redactText("/home/alice/proj/Main.java"))
        .isEqualTo("/home/user/proj/Main.java");
    assertThat(redactor().redactText("projects/-home-alice-proj/s.jsonl"))
        .isEqualTo("projects/-home-user-proj/s.jsonl");
    assertThat(redactor().redactText("/home/bob/x")).isEqualTo("/home/bob/x");
  }

  @Test
  void literalReplacementApplies() {
    assertThat(redactor().redactText("acme corp")).isEqualTo("client corp");
    assertThat(redactor().counts()).isEmpty();
  }

  @Test
  void sameSecretGetsSamePlaceholderAndNewSecretGetsNewNumber() {
    Redactor r = redactor();
    assertThat(r.redactText("sk-ant-aaaaaaaaaaaa and sk-ant-aaaaaaaaaaaa and sk-ant-bbbbbbbbbbbb"))
        .isEqualTo("<REDACTED:token:1> and <REDACTED:token:1> and <REDACTED:token:2>");
    assertThat(r.counts()).containsEntry("anthropic-key", 3);
  }

  @Test
  void structuralFieldsAreUntouchedAndKeyOrderIsKept() {
    String line =
        "{\"uuid\":\"sk-ant-aaaaaaaaaaaa\",\"parentUuid\":\"b\",\"sessionId\":\"s1\","
            + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"type\":\"user\","
            + "\"cwd\":\"/home/alice/proj\",\"message\":{\"id\":\"msg_1\","
            + "\"content\":\"/home/alice/x\"}}";
    assertThat(redactor().redactLine(line))
        .isEqualTo(
            "{\"uuid\":\"sk-ant-aaaaaaaaaaaa\",\"parentUuid\":\"b\",\"sessionId\":\"s1\","
                + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"type\":\"user\","
                + "\"cwd\":\"/home/user/proj\",\"message\":{\"id\":\"msg_1\","
                + "\"content\":\"/home/user/x\"}}");
  }

  @Test
  void pathsInObjectKeysAreRedacted() {
    assertThat(
            redactor()
                .redactLine(
                    "{\"type\":\"file-history-snapshot\",\"snapshot\":{\"trackedFileBackups\":"
                        + "{\"/home/alice/proj/A.java\":{\"backupFileName\":\"x\"}}},"
                        + "\"projects\":{\"-home-alice-proj\":1}}"))
        .isEqualTo(
            "{\"type\":\"file-history-snapshot\",\"snapshot\":{\"trackedFileBackups\":"
                + "{\"/home/user/proj/A.java\":{\"backupFileName\":\"x\"}}},"
                + "\"projects\":{\"-home-user-proj\":1}}");
  }

  @Test
  void secretInsideNestedContentIsRedacted() {
    assertThat(
            redactor()
                .redactLine(
                    "{\"type\":\"user\",\"message\":{\"content\":[{\"text\":\"use sk-ant-zzzzzzzzzzzz\"}]}}"))
        .isEqualTo(
            "{\"type\":\"user\",\"message\":{\"content\":[{\"text\":\"use <REDACTED:token:1>\"}]}}");
  }

  @Test
  void truncatedLineStaysTruncatedAndIsRedactedAsText() {
    assertThat(
            redactor()
                .redactLine(
                    "{\"type\":\"user\",\"message\":{\"content\":\"token sk-ant-abcdefghijklm"))
        .isEqualTo("{\"type\":\"user\",\"message\":{\"content\":\"token <REDACTED:token:1>");
  }

  @Test
  void accountAndOrganizationUuidsAreReplacedWithZeroUuids() {
    Redactor r = redactor();
    String line =
        "{\"type\":\"session-owner\",\"accountUuid\":\"11111111-2222-4333-8444-555555555555\","
            + "\"nested\":{\"organizationUuid\":\"66666666-2222-4333-8444-555555555555\","
            + "\"preCompactOrganizations\":[\"66666666-2222-4333-8444-555555555555\"]}}";
    String redacted =
        "{\"type\":\"session-owner\",\"accountUuid\":\"00000000-0000-4000-8000-00000000000a\","
            + "\"nested\":{\"organizationUuid\":\"00000000-0000-4000-8000-00000000000b\","
            + "\"preCompactOrganizations\":[\"00000000-0000-4000-8000-00000000000b\"]}}";
    assertThat(r.redactLine(line)).isEqualTo(redacted);
    assertThat(r.counts()).containsEntry("identity", 3);
    Redactor second = redactor();
    assertThat(second.redactLine(redacted)).isEqualTo(redacted);
    assertThat(second.counts()).isEmpty();
  }

  @Test
  void identityUuidsInTruncatedOrQuotedJsonAreReplaced() {
    assertThat(
            redactor().redactLine("{\"accountUuid\":\"11111111-2222-4333-8444-555555555555\",\"cw"))
        .isEqualTo("{\"accountUuid\":\"00000000-0000-4000-8000-00000000000a\",\"cw");
    assertThat(
            redactor()
                .redactText(
                    "{\\\"organizationUuid\\\": \\\"66666666-2222-4333-8444-555555555555\\\"}"))
        .isEqualTo("{\\\"organizationUuid\\\": \\\"00000000-0000-4000-8000-00000000000b\\\"}");
  }

  @Test
  void redactingTwiceIsIdempotent() {
    String[] lines = {
      "{\"uuid\":\"u1\",\"cwd\":\"/home/alice/proj\",\"message\":{\"content\":\"sk-ant-aaaaaaaaaaaa"
          + " ANTHROPIC_API_KEY=abc alice@example.com\"}}",
      "{\"uuid\":\"u2\",\"cwd\":\"/home/alice/proj\",\"message\":{\"content\":\"Bearer"
          + " abcdefgh12345678\"}}",
      "{\"type\":\"user\",\"message\":{\"content\":\"trunc sk-ant-bbbbbbbbbbbb",
      "",
    };
    String first = redactAll(redactor(), lines);
    Redactor second = redactor();
    String again = redactAll(second, first.split("\n", -1));
    assertThat(again).isEqualTo(first);
    assertThat(second.counts()).isEmpty();
  }

  private static String redactAll(Redactor r, String[] lines) {
    String[] out = new String[lines.length];
    for (int i = 0; i < lines.length; i++) {
      out[i] = r.redactLine(lines[i]);
    }
    return String.join("\n", out);
  }
}
