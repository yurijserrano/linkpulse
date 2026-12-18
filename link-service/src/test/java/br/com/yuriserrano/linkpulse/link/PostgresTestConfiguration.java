package br.com.yuriserrano.linkpulse.link;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import br.com.yuriserrano.linkpulse.link.service.ShortCodeGenerator;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

@TestConfiguration(proxyBeanMethods = false)
class PostgresTestConfiguration {

    @Bean
    @ServiceConnection
    RabbitMQContainer rabbit() {
        return new RabbitMQContainer("rabbitmq:4.4.2-management-alpine")
                .withAdminUser("linkpulse_test")
                .withAdminPassword(java.util.UUID.randomUUID().toString());
    }

    @Bean
    DynamicPropertyRegistrar publicBase() {
        return registry -> registry.add("link.public-base-url", () -> "https://short.example/gateway/");
    }

    @Bean
    @Primary
    ScriptedCodes scriptedCodes() {
        return new ScriptedCodes();
    }

    static class ScriptedCodes extends ShortCodeGenerator {
        private final Queue<String> pending = new ConcurrentLinkedQueue<>();

        void use(String... codes) {
            pending.clear();
            pending.addAll(List.of(codes));
        }

        @Override
        public String generate() {
            String code = pending.poll();
            return code == null ? super.generate() : code;
        }
    }

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:17.12-alpine");
    }
}
