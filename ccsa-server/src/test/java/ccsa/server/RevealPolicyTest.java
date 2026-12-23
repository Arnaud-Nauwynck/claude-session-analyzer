package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.server.security.RevealPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

/** Who may see unmasked secrets. */
class RevealPolicyTest {

  private static RevealPolicy boundTo(String address) {
    return new RevealPolicy(new MockEnvironment().withProperty("server.address", address));
  }

  private static MockHttpServletRequest request(String peer, String host) {
    MockHttpServletRequest r = new MockHttpServletRequest();
    r.setRemoteAddr(peer);
    r.setServerName(host);
    return r;
  }

  @Test
  void allowsALocalRequestToALoopbackServer() {
    assertThat(boundTo("127.0.0.1").allows(request("127.0.0.1", "localhost"))).isTrue();
    assertThat(boundTo("::1").allows(request("0:0:0:0:0:0:0:1", "[::1]"))).isTrue();
  }

  @Test
  void refusesAServerOpenToTheNetwork() {
    assertThat(boundTo("0.0.0.0").allows(request("127.0.0.1", "localhost"))).isFalse();
  }

  @Test
  void refusesARemotePeerAForeignHostAndAProxy() {
    RevealPolicy policy = boundTo("127.0.0.1");
    assertThat(policy.allows(request("10.0.0.5", "localhost"))).isFalse();
    assertThat(policy.allows(request("127.0.0.1", "rebound.example.com"))).isFalse();
    MockHttpServletRequest proxied = request("127.0.0.1", "localhost");
    proxied.addHeader("X-Forwarded-For", "10.0.0.5");
    assertThat(policy.allows(proxied)).isFalse();
  }
}
