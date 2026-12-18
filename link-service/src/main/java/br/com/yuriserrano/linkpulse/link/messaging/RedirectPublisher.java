package br.com.yuriserrano.linkpulse.link.messaging;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.stereotype.Component;

@Component
public class RedirectPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(RedirectPublisher.class);
    private static final long BUDGET = TimeUnit.SECONDS.toNanos(1);
    private final ThreadPoolExecutor pending = worker("redirect-dispatch", 64);
    private final ThreadPoolExecutor io = worker("redirect-send", 1);
    private final Sender sender;
    private final MeterRegistry metrics;

    @FunctionalInterface
    interface Sender {
        CorrelationData send(RedirectRequested event, long deadline);
    }

    RedirectPublisher(Sender sender, MeterRegistry metrics) {
        this.sender = sender;
        this.metrics = metrics;
    }

    private static ThreadPoolExecutor worker(String name, int capacity) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().name(name).daemon().factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    public void submit(String code) {
        var event = RedirectRequested.create(code);
        long deadline = System.nanoTime() + BUDGET;
        try {
            pending.execute(() -> publish(event, deadline));
            count("submitted");
        } catch (RejectedExecutionException full) {
            count("discarded");
        }
    }

    private void publish(RedirectRequested event, long deadline) {
        String outcome;
        try {
            outcome = attempt(event, deadline);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            outcome = "interrupted";
        } catch (ExecutionException | RuntimeException failed) {
            outcome = "send-failed";
        }
        count(outcome);
        if (!"routed".equals(outcome)) {
            LOG.warn("Redirect publication outcome={} eventId={}", outcome, event.eventId());
        }
    }

    private String attempt(RedirectRequested event, long deadline) throws InterruptedException, ExecutionException {
        if (deadline - System.nanoTime() <= 0) {
            return "expired";
        }
        var task = io.submit(() -> sender.send(event, deadline));
        CorrelationData correlation;
        try {
            correlation = task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timeout) {
            task.cancel(true);
            return "send-timeout";
        }
        if (correlation == null) {
            return "expired";
        }
        try {
            var confirm = correlation.getFuture().get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (correlation.getReturned() != null) {
                return "unroutable";
            }
            return confirm.ack() ? "routed" : "nack";
        } catch (TimeoutException timeout) {
            return "confirm-timeout";
        }
    }

    private void count(String outcome) {
        metrics.counter("linkpulse.redirect.publication", "outcome", outcome).increment();
    }

    @PreDestroy
    void stop() {
        pending.shutdownNow();
        io.shutdownNow();
    }
}
