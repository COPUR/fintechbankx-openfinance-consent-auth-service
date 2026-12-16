package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OutboxRelay;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.SpringDataOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The relay is off unless OUTBOX_RELAY_ENABLED (openfinance.outbox.relay.enabled)
 * is true: the platform default until a namespace has MSK egress.
 */
class OutboxRelayDefaultTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(OutboxConfiguration.class)
            .withBean(SpringDataOutboxRepository.class, () -> mock(SpringDataOutboxRepository.class))
            .withBean(KafkaTemplate.class, () -> mock(KafkaTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new);

    @Test
    void relayIsOffWhenNotConfigured() {
        runner.run(context -> assertThat(context).doesNotHaveBean(OutboxRelay.class));
    }

    @Test
    void relayRunsOnlyWhenExplicitlyEnabled() {
        runner.withPropertyValues("openfinance.outbox.relay.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(OutboxRelay.class);
                    assertThat(context.getBean(MeterRegistry.class).get("outbox.relay.halted")
                            .tag("service", "svc-of-consent-authorization").gauge().value()).isZero();
                });
        runner.withPropertyValues("openfinance.outbox.relay.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(OutboxRelay.class));
    }
}
