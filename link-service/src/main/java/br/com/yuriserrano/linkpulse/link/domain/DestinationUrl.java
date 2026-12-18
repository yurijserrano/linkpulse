package br.com.yuriserrano.linkpulse.link.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;

public record DestinationUrl(String value) {

    public static final int MAX_LENGTH = 2048;

    public DestinationUrl {
        if (value == null || value.isBlank() || value.length() > MAX_LENGTH
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(value)) {
            throw new InvalidDestinationException();
        }

        try {
            URI uri = new URI(value).parseServerAuthority();
            String host = uri.getHost();
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || host == null || !validHost(host) || uri.getRawUserInfo() != null
                    || uri.getRawAuthority().endsWith(":") || uri.getPort() == 0 || uri.getPort() > 65535) {
                throw new InvalidDestinationException();
            }
        } catch (URISyntaxException ex) {
            throw new InvalidDestinationException();
        }
    }

    private static boolean validHost(String host) {
        if (host.startsWith("[")) {
            return !host.contains("%");
        }
        String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (name.length() > 253) {
            return false;
        }
        for (String label : name.split("\\.")) {
            if (label.length() > 63) {
                return false;
            }
        }
        return true;
    }
}
