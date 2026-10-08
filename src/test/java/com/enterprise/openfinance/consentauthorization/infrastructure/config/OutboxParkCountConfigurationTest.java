package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OperatorParkCounter;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.SpringDataOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The operator-park count runs on its own schedule, whether or not the relay is enabled. */
class OutboxParkCountConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OutboxConfiguration.class)
            .withBean(SpringDataOutboxRepository.class, () -> mock(SpringDataOutboxRepository.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withPropertyValues("openfinance.outbox.relay.enabled=false");

    @Test
    void operatorParksAreCountedWhileTheRelayIsOff() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(OperatorParkCounter.class);
            assertThat(context).hasSingleBean(OutboxConfiguration.ParkCountSchedule.class);
        });
    }

    @Test
    void theParkCountCanBeSwitchedOff() {
        runner.withPropertyValues("openfinance.outbox.park-count.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(OutboxConfiguration.ParkCountSchedule.class));
    }
}
