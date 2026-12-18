package br.com.yuriserrano.linkpulse.analytics.domain;

import java.time.Instant;

public record RedirectStatistics(long totalRedirects, Instant lastRedirectAt) {
}
