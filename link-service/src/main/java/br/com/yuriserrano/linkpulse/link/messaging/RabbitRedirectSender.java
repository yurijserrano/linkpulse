package br.com.yuriserrano.linkpulse.link.messaging;

import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class RabbitRedirectSender implements RedirectPublisher.Sender {

    private final RabbitTemplate rabbit;
    private final JsonMapper mapper;

    RabbitRedirectSender(RabbitTemplate rabbit, JsonMapper mapper) {
        this.rabbit = rabbit;
        this.mapper = mapper;
    }

    @Override
    public CorrelationData send(RedirectRequested event, long deadline) {
        var correlation = new CorrelationData(event.eventId().toString());
        var message = MessageBuilder.withBody(mapper.writeValueAsBytes(event))
                .setMessageId(correlation.getId())
                .setContentType("application/json")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();

        // Recheck after channel acquisition and any reconnect declarations.
        return rabbit.invoke(operations -> {
            if (deadline - System.nanoTime() <= 0 || Thread.currentThread().isInterrupted()) {
                return null;
            }
            operations.send(RedirectTopology.EXCHANGE, RedirectRequested.ROUTING_KEY, message, correlation);
            return correlation;
        });
    }
}
