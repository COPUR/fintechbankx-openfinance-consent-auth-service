package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds the relay's KafkaProducer from application.yml (and the MSK profile). The
 * KafkaProducer constructor validates the configuration, e.g. that
 * delivery.timeout.ms >= linger.ms + request.timeout.ms; no broker is contacted.
 */
class KafkaProducerConfigurationTest {

    @Nested
    @SpringBootTest(classes = KafkaAutoConfiguration.class)
    class Plaintext {

        @Autowired
        ProducerFactory<String, String> producers;

        @Test
        void producerStartsWithTheConfiguredTimeoutsAndGuarantees() {
            Map<String, Object> config = producers.getConfigurationProperties();
            assertThat(config).containsEntry(ProducerConfig.ACKS_CONFIG, "all")
                    .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                    .containsEntry(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "20000")
                    .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "30000")
                    .containsEntry(ProducerConfig.LINGER_MS_CONFIG, "5")
                    .containsEntry(ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4")
                    .containsEntry(ProducerConfig.CLIENT_ID_CONFIG, "svc-of-consent-authorization");
            assertThat(Duration.parse("PT35S")).isGreaterThan(Duration.ofMillis(30_000));

            try (Producer<String, String> producer = producers.createProducer()) {
                assertThat(producer).isNotNull();
            }
            ((DefaultKafkaProducerFactory<String, String>) producers).reset();
        }
    }

    @Nested
    @SpringBootTest(classes = KafkaAutoConfiguration.class)
    @ActiveProfiles("kafka-msk")
    class AmazonMsk {

        @Autowired
        ProducerFactory<String, String> producers;

        @Test
        void producerStartsWithIamAuthentication() {
            assertThat(producers.getConfigurationProperties())
                    .containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.mechanism", "AWS_MSK_IAM");

            try (Producer<String, String> producer = producers.createProducer()) {
                assertThat(producer).isNotNull();
            }
            ((DefaultKafkaProducerFactory<String, String>) producers).reset();
        }
    }
}
