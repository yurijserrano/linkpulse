package br.com.yuriserrano.linkpulse.analytics.messaging;

import java.sql.SQLException;

import br.com.yuriserrano.linkpulse.analytics.domain.RedirectRequestEvent;
import br.com.yuriserrano.linkpulse.analytics.service.AnalyticsService;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageListener;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;

@Component
class RedirectConsumer implements MessageListener {

    private static final Logger LOG = LoggerFactory.getLogger(RedirectConsumer.class);
    private static final int MAX_ATTEMPTS = 3;
    private final RedirectDecoder decoder = new RedirectDecoder();
    private final AnalyticsService analytics;
    private final MeterRegistry metrics;

    RedirectConsumer(AnalyticsService analytics, MeterRegistry metrics) {
        this.analytics = analytics;
        this.metrics = metrics;
    }

    @Override
    public void onMessage(Message message) {
        var properties = message.getMessageProperties();
        if (!"application/json".equalsIgnoreCase(properties.getContentType())) {
            throw reject("content-type");
        }
        RedirectRequestEvent event;
        try {
            event = decoder.decode(properties.getReceivedRoutingKey(), message.getBody());
        } catch (IllegalArgumentException invalid) {
            throw reject(invalid.getMessage());
        }

        for (int attempt = 1; ; attempt++) {
            AnalyticsService.Registration result;
            try {
                // The proxied service commits its independent transaction before returning.
                result = analytics.register(event);
            } catch (RuntimeException failure) {
                if (!isTransient(failure)) {
                    throw reject("permanent-failure");
                }
                if (attempt == MAX_ATTEMPTS) {
                    throw reject("retries-exhausted");
                }
                count("retry");
                try {
                    Thread.sleep(100L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw reject("interrupted");
                }
                continue;
            }
            count(result.name());
            return;
        }
    }

    private boolean isTransient(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException || cause instanceof CannotCreateTransactionException
                    || cause instanceof DataAccessResourceFailureException) {
                return true;
            }
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && sql.getSQLState().matches("08...|40...|53...|57P0[123]")) {
                return true;
            }
        }
        return false;
    }

    private AmqpRejectAndDontRequeueException reject(String reason) {
        count(reason);
        LOG.warn("Redirect event rejected reason={}", reason);
        return new AmqpRejectAndDontRequeueException(reason);
    }

    private void count(String outcome) {
        metrics.counter("linkpulse.redirect.consumption", "outcome", outcome).increment();
    }
}
