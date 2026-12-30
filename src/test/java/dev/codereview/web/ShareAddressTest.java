package dev.codereview.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ShareAddressTest {

    @Test
    void prefersTheConfiguredAddress() {
        assertThat(new ShareAddress("https://nazaar.example.com/", "0.0.0.0").of(at("localhost")))
                .isEqualTo("https://nazaar.example.com");
        assertThat(new ShareAddress("javascript:alert(1)", "127.0.0.1").of(at("localhost"))).isEmpty();
    }

    @Test
    void replacesOnlyAnAddressThatMeansThisComputer() {
        assertThat(new ShareAddress("", "0.0.0.0").of(at("nazaar.example.com"))).isEmpty();
        assertThat(new ShareAddress("", "127.0.0.1").of(at("localhost"))).isEmpty();
        // Empty when the computer that runs this test has no network.
        assertThat(new ShareAddress("", "0.0.0.0").of(at("localhost"))).matches("|http://[\\d.]+:6297")
                .doesNotContain("127.0.0.1");
    }

    private static MockHttpServletRequest at(String name) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setServerName(name);
        request.setServerPort(6297);
        return request;
    }
}
