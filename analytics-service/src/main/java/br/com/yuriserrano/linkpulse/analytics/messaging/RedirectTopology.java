package br.com.yuriserrano.linkpulse.analytics.messaging;

import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class RedirectTopology {

    public static final String EXCHANGE = "linkpulse.events";
    public static final String QUEUE = "linkpulse.analytics.redirect.requests.v1";
    public static final String DEAD_QUEUE = QUEUE + ".dead";
    private static final String DEAD_EXCHANGE = EXCHANGE + ".dead";

    @Bean
    SimpleMessageListenerContainer redirectListener(ConnectionFactory connection, RedirectConsumer consumer) {
        var listener = new SimpleMessageListenerContainer(connection);
        listener.setQueueNames(QUEUE);
        listener.setAcknowledgeMode(AcknowledgeMode.AUTO);
        listener.setDefaultRequeueRejected(false);
        listener.setMissingQueuesFatal(false);
        listener.setRecoveryInterval(5000);
        listener.setPrefetchCount(4);
        listener.setBatchSize(1);
        listener.setDeBatchingEnabled(false);
        listener.setMessageListener(consumer);
        listener.setErrorHandler(error -> LoggerFactory.getLogger(RedirectTopology.class)
                .warn("Listener failure, rejecting without requeue: {}", error.getClass().getSimpleName()));
        return listener;
    }

    @Bean
    Declarables redirectRoutes() {
        var events = new DirectExchange(EXCHANGE, true, false);
        var dead = new DirectExchange(DEAD_EXCHANGE, true, false);
        var queue = QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_EXCHANGE)
                .deadLetterRoutingKey(RedirectDecoder.ROUTING_KEY)
                .build();
        var rejected = QueueBuilder.durable(DEAD_QUEUE).build();
        return new Declarables(events, dead, queue, rejected,
                BindingBuilder.bind(queue).to(events).with(RedirectDecoder.ROUTING_KEY),
                BindingBuilder.bind(rejected).to(dead).with(RedirectDecoder.ROUTING_KEY));
    }
}
