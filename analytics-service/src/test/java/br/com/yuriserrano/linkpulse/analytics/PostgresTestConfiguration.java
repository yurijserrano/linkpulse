package br.com.yuriserrano.linkpulse.analytics;

import java.util.UUID;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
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
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:17.12-alpine")
                .withDatabaseName("analytics")
                .withUsername("analytics_test")
                .withPassword(UUID.randomUUID().toString());
    }
}
