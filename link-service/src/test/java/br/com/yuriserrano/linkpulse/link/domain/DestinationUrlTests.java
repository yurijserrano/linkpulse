package br.com.yuriserrano.linkpulse.link.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DestinationUrlTests {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://github.com", "HTTP://Example.COM:1/a/../b/%2F?q=x+y&q=%20#part",
            "https://[2001:db8::1]:65535/", "http://127.0.0.1:8080",
            "http://localhost/", "https://xn--bcher-kva.example/%C3%A9"
    })
    void preservesOriginalText(String url) {
        assertThat(new DestinationUrl(url).value()).isEqualTo(url);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ", "/relative", "//example.org", "http:///a", "https:opaque", "ftp://example.org",
            "javascript:alert(1)", "https://bad_host", "https://-invalid.example", "https://256.1.2.3",
            "https://example.org:", "http://a:-1", "http://a:0", "https://a:65536", "http://a:abc",
            "http://a:999999999999", "https://user:password@example.org", "http://@example.org",
            "http://host/path with spaces", "https://example.org/é", "https://example.org/%GG",
            "https://a/\r\nLocation:bad", "http://[fe80::1%25eth0]/", " https://example.org"
    })
    void rejectsInvalidDestinations(String url) {
        assertThatThrownBy(() -> new DestinationUrl(url)).isInstanceOf(InvalidDestinationException.class);
    }

    @Test
    void enforcesInclusiveLengthLimit() {
        String url = "https://a/" + "x".repeat(2038);
        assertThat(new DestinationUrl(url).value()).hasSize(2048);
        assertThatThrownBy(() -> new DestinationUrl(url + "x")).isInstanceOf(InvalidDestinationException.class);
    }

    @Test
    void rejectsOversizedDnsLabels() {
        String url = "https://" + "a".repeat(64) + ".example";
        assertThatThrownBy(() -> new DestinationUrl(url)).isInstanceOf(InvalidDestinationException.class);
    }
}
