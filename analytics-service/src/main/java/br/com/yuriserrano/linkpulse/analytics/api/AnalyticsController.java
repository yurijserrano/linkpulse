package br.com.yuriserrano.linkpulse.analytics.api;

import java.time.Instant;

import br.com.yuriserrano.linkpulse.analytics.domain.InvalidShortCodeException;
import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AnalyticsController {

    private final AnalyticsService analytics;

    public AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/api/v1/analytics/{code}")
    public AnalyticsResponse get(@PathVariable String code, HttpServletRequest request) {
        // Spring removes matrix parameters when binding path variables.
        String path = request.getRequestURI();
        if (path.indexOf(';', path.lastIndexOf('/') + 1) >= 0) {
            throw new InvalidShortCodeException();
        }
        ShortCode shortCode = new ShortCode(code);
        RedirectStatistics statistics = analytics.statistics(shortCode);
        return new AnalyticsResponse(shortCode.value(), statistics.totalRedirects(), statistics.lastRedirectAt());
    }

    public record AnalyticsResponse(String code, long totalRedirects, Instant lastRedirectAt) {
    }
}
