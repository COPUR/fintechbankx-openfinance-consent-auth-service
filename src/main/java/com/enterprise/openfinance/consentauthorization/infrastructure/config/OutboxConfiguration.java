package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.ConsentEventEnvelopeFactory;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OutboxEventJpaEntity;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OutboxRelay;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.SpringDataOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;

@Configuration
@ConditionalOnProperty(prefix = "openfinance.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxConfiguration {

    static final String SERVICE_ID = "svc-of-consent-authorization";

    @Bean
    ConsentEventEnvelopeFactory consentEventEnvelopeFactory(ObjectMapper objectMapper) {
        return new ConsentEventEnvelopeFactory(objectMapper);
    }

    /**
     * Platform metric outbox_pending_events{service="svc-of-consent-authorization"}:
     * consent events written but not yet on Kafka. Alert on sustained growth.
     */
    @Bean
    Gauge outboxPendingEventsGauge(MeterRegistry registry, SpringDataOutboxRepository outbox) {
        return Gauge.builder("outbox.pending.events", outbox,
                        repository -> repository.countByStatus(OutboxEventJpaEntity.STATUS_PENDING))
                .description("Consent events written to the outbox but not yet published to Kafka")
                .tag("service", SERVICE_ID)
                .register(registry);
    }

    /**
     * Platform metric outbox_parked_events{service="svc-of-consent-authorization"}:
     * events the relay gave up on (non-retryable failure, or 24 h of retryable
     * failures). Later events of the same consent wait behind them. Alert on > 0.
     */
    @Bean
    Gauge outboxParkedEventsGauge(MeterRegistry registry, SpringDataOutboxRepository outbox) {
        return Gauge.builder("outbox.parked.events", outbox,
                        repository -> repository.countByStatus(OutboxEventJpaEntity.STATUS_PARKED))
                .description("Consent events parked by the outbox relay; they and later events of the same consent need replay")
                .tag("service", SERVICE_ID)
                .register(registry);
    }

    /**
     * The relay runs in every replica; a PostgreSQL advisory lock lets one of
     * them publish at a time. Off unless openfinance.outbox.relay.enabled=true
     * (OUTBOX_RELAY_ENABLED): the platform default until the namespace has MSK
     * egress. Events wait in outbox_event meanwhile.
     */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "openfinance.outbox.relay.enabled", havingValue = "true")
    static class RelayConfiguration {

        @Bean
        OutboxRelay outboxRelay(SpringDataOutboxRepository outbox,
                                KafkaTemplate<String, String> kafka,
                                PlatformTransactionManager transactionManager,
                                Clock clock,
                                @Value("${openfinance.outbox.relay.batch-size:100}") int batchSize,
                                @Value("${openfinance.outbox.relay.send-timeout:PT35S}") Duration sendTimeout,
                                @Value("${openfinance.outbox.retention:P7D}") Duration retention,
                                @Value("${openfinance.outbox.relay.initial-backoff:PT1S}") Duration initialBackoff,
                                @Value("${openfinance.outbox.relay.max-backoff:PT5M}") Duration maxBackoff,
                                @Value("${openfinance.outbox.relay.park-after:PT24H}") Duration parkAfter) {
            return new OutboxRelay(outbox, kafka, new TransactionTemplate(transactionManager), clock,
                    batchSize, sendTimeout, retention, new OutboxRelay.RetryPolicy(initialBackoff, maxBackoff, parkAfter));
        }

        @Bean
        RelaySchedule relaySchedule(OutboxRelay relay) {
            return new RelaySchedule(relay);
        }
    }

    static class RelaySchedule {
        private final OutboxRelay relay;

        RelaySchedule(OutboxRelay relay) {
            this.relay = relay;
        }

        @Scheduled(fixedDelayString = "${openfinance.outbox.relay.interval:PT1S}")
        void relay() {
            relay.relayOnce();
        }

        @Scheduled(cron = "${openfinance.outbox.purge-cron:0 15 3 * * *}")
        void purge() {
            relay.purgePublished();
        }
    }
}
