package br.com.yuriserrano.linkpulse.link.messaging;

import com.rabbitmq.client.impl.nio.NioParams;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.rabbitmq.autoconfigure.ConnectionFactoryCustomizer;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class RedirectTopology {

    public static final String EXCHANGE = "linkpulse.events";
    public static final String QUEUE = "linkpulse.analytics.redirect.requests.v1";
    public static final String DEAD_QUEUE = QUEUE + ".dead";
    private static final String DEAD_EXCHANGE = EXCHANGE + ".dead";

    @Bean
    ApplicationRunner openPublisherConnection(RabbitTemplate rabbit) {
        return args -> {
            try {
                // Opening a connection triggers RabbitAdmin, including after reconnect.
                rabbit.execute(channel -> null);
            } catch (AmqpException unavailable) {
                LoggerFactory.getLogger(RedirectTopology.class)
                        .warn("Broker unavailable at startup. Later sends will reconnect.");
            }
        };
    }

    @Bean
    ConnectionFactoryCustomizer boundedNetworkOperations() {
        return client -> {
            client.setHandshakeTimeout(500);
            client.setChannelRpcTimeout(500);
            client.setNioParams(new NioParams().setNbIoThreads(1)
                    .setWriteQueueCapacity(64).setWriteEnqueuingTimeoutInMs(100));
            client.useNio();
        };
    }

    @Bean
    Declarables redirectRoutes() {
        var events = new DirectExchange(EXCHANGE, true, false);
        var dead = new DirectExchange(DEAD_EXCHANGE, true, false);
        var queue = QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_EXCHANGE)
                .deadLetterRoutingKey(RedirectRequested.ROUTING_KEY)
                .build();
        var rejected = QueueBuilder.durable(DEAD_QUEUE).build();
        return new Declarables(events, dead, queue, rejected,
                BindingBuilder.bind(queue).to(events).with(RedirectRequested.ROUTING_KEY),
                BindingBuilder.bind(rejected).to(dead).with(RedirectRequested.ROUTING_KEY));
    }
}
