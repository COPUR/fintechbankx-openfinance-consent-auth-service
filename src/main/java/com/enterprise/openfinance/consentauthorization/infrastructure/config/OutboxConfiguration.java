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
import java.time.Instant;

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
     * Gauge outbox_parked_rows{service="svc-of-consent-authorization"}: rows parked right
     * now, by a payload error or by an operator (ADR-021 decision 4). Later events of the
     * same consent wait behind them. Not named outbox.parked.events: that is the counter
     * outbox_parked_events_total{exception} (OutboxRelay, platform alert OutboxEventsParked),
     * and Prometheus refuses a gauge and a counter sharing a base name.
     */
    @Bean
    Gauge outboxParkedEventsGauge(MeterRegistry registry, SpringDataOutboxRepository outbox) {
        return Gauge.builder("outbox.parked.rows", outbox,
                        repository -> repository.countByStatus(OutboxEventJpaEntity.STATUS_PARKED))
                .description("Consent events parked in the outbox; they and later events of the same consent need an operator")
                .tag("service", SERVICE_ID)
                .register(registry);
    }

    /**
     * Platform metric outbox_oldest_pending_age_seconds{service="svc-of-consent-authorization"}:
     * how long the oldest pending row has waited since it was written to the outbox (0 when
     * none is pending). Non-payload failures never park rows, so this is the signal for a
     * stuck relay; the runbook alert on it pages the owning squad.
     */
    @Bean
    Gauge outboxOldestPendingAgeGauge(MeterRegistry registry, SpringDataOutboxRepository outbox, Clock clock) {
        return Gauge.builder("outbox.oldest.pending.age.seconds", outbox, repository -> {
                    Instant oldest = repository.oldestPendingEnqueuedAt();
                    return oldest == null ? 0 : Math.max(0, Duration.between(oldest, clock.instant()).toSeconds());
                })
                .description("Age of the oldest consent event waiting in the outbox")
                .baseUnit("seconds")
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
                                MeterRegistry registry) {
            return new OutboxRelay(outbox, kafka, new TransactionTemplate(transactionManager), clock,
                    batchSize, sendTimeout, retention, new OutboxRelay.RetryPolicy(initialBackoff, maxBackoff), registry);
        }

        /**
         * Platform metric outbox_relay_halted{service="svc-of-consent-authorization"}: 1 while
         * the relay is stopped by a non-payload error (authorization, broker, producer,
         * unclassified) and backing off (ADR-021 decision 4); no row is parked meanwhile.
         */
        @Bean
        Gauge outboxRelayHaltedGauge(MeterRegistry registry, OutboxRelay relay) {
            return Gauge.builder("outbox.relay.halted", relay, r -> r.isHalted() ? 1 : 0)
                    .description("1 while the outbox relay is stopped by a failure that is not the event's fault")
                    .tag("service", SERVICE_ID)
                    .register(registry);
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
