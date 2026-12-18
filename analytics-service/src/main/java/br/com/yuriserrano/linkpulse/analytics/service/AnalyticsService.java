package br.com.yuriserrano.linkpulse.analytics.service;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.domain.RedirectStatistics;
import br.com.yuriserrano.linkpulse.analytics.domain.ShortCode;
import br.com.yuriserrano.linkpulse.analytics.persistence.RedirectEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnalyticsService {

    public enum Registration {
        REGISTERED, DUPLICATE
    }

    private final RedirectEventRepository events;

    public AnalyticsService(RedirectEventRepository events) {
        this.events = events;
    }

    // Commit registration before returning, even if the caller has an outer transaction.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Registration register(RedirectRequestEvent event) {
        int inserted = events.insert(event.eventId(), event.code().value(), event.occurredAt());
        return inserted == 1 ? Registration.REGISTERED : Registration.DUPLICATE;
    }

    @Transactional(readOnly = true)
    public RedirectStatistics statistics(ShortCode code) {
        return events.statistics(code.value());
    }
}
