package br.com.yuriserrano.linkpulse.analytics.domain;

import java.util.regex.Pattern;

public record ShortCode(String value) {

    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9]{8}");

    public ShortCode {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new InvalidShortCodeException();
        }
    }
}
