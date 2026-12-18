package br.com.yuriserrano.linkpulse.analytics.messaging;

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
