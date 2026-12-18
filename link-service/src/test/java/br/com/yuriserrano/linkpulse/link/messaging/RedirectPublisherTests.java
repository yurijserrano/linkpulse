package br.com.yuriserrano.linkpulse.link.messaging;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CorrelationData;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class RedirectPublisherTests {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private RedirectPublisher publisher;

    @AfterEach
    void close() {
        publisher.stop();
        meters.close();
    }

    @Test
    void saturationDiscardsWithoutCallerRunsOrExtraSenders() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        publisher = new RedirectPublisher((event, deadline) -> {
            attempts.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return confirmed(true);
        }, meters);

        try {
            publisher.submit("Busy0001");
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 65; i++) {
                publisher.submit("Busy0001");
            }
            assertThat(count("submitted")).isEqualTo(65);
            assertThat(count("discarded")).isOne();
            assertThat(attempts.get()).isOne();
            assertThat(count("routed")).isZero();
        } finally {
            release.countDown();
        }
    }

    @Test
    void stalledSendTimesOutAndLaterWorkCanProceed() {
        var attempts = new AtomicInteger();
        publisher = new RedirectPublisher((event, deadline) -> {
            if (attempts.incrementAndGet() == 1) {
                try {
                    new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return confirmed(true);
        }, meters);
        publisher.submit("Slow0001");
        awaitOutcome("send-timeout");
        publisher.submit("Next0001");
        awaitOutcome("routed");
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void missingConfirmIsUnknownAndNeverReportedAsRouted() {
        publisher = new RedirectPublisher((event, deadline) -> new CorrelationData(), meters);
        publisher.submit("Slow0002");
        awaitOutcome("confirm-timeout");
        assertThat(count("routed")).isZero();
    }

    @Test
    void negativeConfirmIsNotSuccess() {
        publisher = new RedirectPublisher((event, deadline) -> confirmed(false), meters);
        publisher.submit("Nack0001");
        awaitOutcome("nack");
        assertThat(count("routed")).isZero();
    }

    private CorrelationData confirmed(boolean ack) {
        var correlation = new CorrelationData();
        correlation.getFuture().complete(new CorrelationData.Confirm(ack, null));
        return correlation;
    }

    private double count(String outcome) {
        return meters.counter("linkpulse.redirect.publication", "outcome", outcome).count();
    }

    private void awaitOutcome(String outcome) {
        await().atMost(Duration.ofSeconds(4)).until(() -> count(outcome) == 1);
    }
}
