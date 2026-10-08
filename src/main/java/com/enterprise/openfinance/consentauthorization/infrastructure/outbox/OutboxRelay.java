package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Relays committed outbox rows to Kafka in insertion order.
 *
 * <p>One replica relays at a time (Postgres advisory lock), so the service can
 * scale out without reordering a consent's events. Consumers de-duplicate on
 * eventId, which makes the at-least-once delivery safe.
 *
 * <p>Failure policy, ADR-021 decision 4 (adr-runbooks):
 * <ul>
 *   <li>payload errors (RecordTooLarge, Serialization, InvalidTopic) park the row and
 *       the relay continues: that record can never be sent. Only its consent's later
 *       rows are held back;</li>
 *   <li>all other errors (authorization, broker unavailable, timeouts, a producer that
 *       cannot be built, anything unclassified) never park a row automatically, however
 *       long they last. The relay stops the batch without marking anything, so ordering
 *       is kept, and retries with backoff: after the n-th halted run in a row it skips
 *       runs for {@code initialBackoff * 2^(n-1)}, capped at {@code maxBackoff}.</li>
 * </ul>
 * Signals: {@code outbox.oldest.pending.age.seconds} (pages the owning squad),
 * {@code outbox.send.failures} tagged by exception class only, {@code outbox.relay.halted},
 * and the counter {@code outbox.parked.events} (outbox_parked_events_total, one increment
 * per parked row; the platform alert OutboxEventsParked fires on any increase). Only an
 * operator parks a row for any other reason, by hand with a recorded reason
 * ({@code scripts/ops/outbox-park.sh}); the relay counts each such park once, under its
 * lock, with exception="OperatorPark". Stored errors
 * and metric tags carry exception class names only, never consent, customer or
 * account ids.
 */
public class OutboxRelay {

    static final long RELAY_LOCK_KEY = 0x6F665F636F6E73L; // "of_cons"
    /** Correlation id prefix of rows enqueued by db/backfill (no FAPI interaction behind them). */
    static final String BACKFILL_CORRELATION_PREFIX = "backfill:";
    static final String FAILURE_COUNTER = "outbox.send.failures";
    static final String PARKED_COUNTER = "outbox.parked.events";
    static final String OPERATOR_PARK = "OperatorPark";
    static final String SERVICE_ID = "svc-of-consent-authorization";
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Backoff of the whole relay after a run stopped on a non-payload error. */
    public record RetryPolicy(Duration initialBackoff, Duration maxBackoff) {
        public static final RetryPolicy DEFAULT = new RetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(5));

        public RetryPolicy {
            if (initialBackoff.isNegative() || initialBackoff.isZero() || maxBackoff.compareTo(initialBackoff) < 0) {
                throw new IllegalArgumentException("outbox retry policy needs 0 < initial-backoff <= max-backoff");
            }
        }

        /** initialBackoff * 2^(halts-1), capped at maxBackoff. */
        Duration backoffAfter(int halts) {
            Duration backoff = initialBackoff;
            for (int i = 1; i < halts && backoff.compareTo(maxBackoff) < 0; i++) {
                backoff = backoff.multipliedBy(2);
            }
            return backoff.compareTo(maxBackoff) > 0 ? maxBackoff : backoff;
        }
    }

    private final SpringDataOutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Duration retention;
    private final RetryPolicy retryPolicy;
    private final MeterRegistry meters;
    private final AtomicBoolean halted = new AtomicBoolean(false);
    private int consecutiveHalts;
    private Instant haltedUntil = Instant.MIN;

    public OutboxRelay(SpringDataOutboxRepository outbox, KafkaTemplate<String, String> kafka,
                       TransactionTemplate transactions, Clock clock, int batchSize,
                       Duration sendTimeout, Duration retention) {
        this(outbox, kafka, transactions, clock, batchSize, sendTimeout, retention, RetryPolicy.DEFAULT, null);
    }

    public OutboxRelay(SpringDataOutboxRepository outbox, KafkaTemplate<String, String> kafka,
                       TransactionTemplate transactions, Clock clock, int batchSize,
                       Duration sendTimeout, Duration retention, RetryPolicy retryPolicy, MeterRegistry meters) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.transactions = transactions;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
        this.retryPolicy = retryPolicy;
        this.meters = meters;
    }

    /**
     * @return number of events published in this run
     */
    public int relayOnce() {
        if (clock.instant().isBefore(haltedUntil)) {
            return 0; // backing off after a run stopped on a non-payload error
        }
        Integer published = transactions.execute(status -> {
            if (!outbox.tryRelayLock(RELAY_LOCK_KEY)) {
                return 0;
            }
            countOperatorParks();
            List<OutboxEventJpaEntity> batch = outbox.findRelayableBatch(batchSize);
            Set<String> heldBack = new HashSet<>();
            int sent = 0;
            boolean stopped = false;
            for (OutboxEventJpaEntity row : batch) {
                if (heldBack.contains(row.getAggregateId())) {
                    continue; // an earlier event of this consent was parked in this run
                }
                try {
                    kafka.send(toRecord(row)).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                    row.markPublished(clock.instant());
                    sent++;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break; // shutting down; the row stays as it was
                } catch (Exception e) {
                    String error = rootCause(e).getClass().getSimpleName();
                    countFailure(error);
                    if (isPayloadError(rootCause(e))) {
                        row.markPayloadError(clock.instant(), error);
                        countParked(error);
                        heldBack.add(row.getAggregateId());
                        log.error("Outbox event {} to {} parked: payload error {}; later events of consent {} are held back",
                                row.getEventId(), row.getTopic(), error, row.getAggregateId());
                        continue;
                    }
                    log.error("Outbox relay stopped by {}: nothing was marked; the batch is retried after backoff",
                            error, e);
                    stopped = true;
                    break;
                }
            }
            recordHalt(stopped);
            return sent;
        });
        return published == null ? 0 : published;
    }

    /** True when the last run stopped on a non-payload error and the relay is backing off. */
    public boolean isHalted() {
        return halted.get();
    }

    private synchronized void recordHalt(boolean stopped) {
        halted.set(stopped);
        if (stopped) {
            consecutiveHalts++;
            haltedUntil = clock.instant().plus(retryPolicy.backoffAfter(consecutiveHalts));
        } else {
            consecutiveHalts = 0;
            haltedUntil = Instant.MIN;
        }
    }

    private void countFailure(String exceptionClass) {
        if (meters != null) {
            Counter.builder(FAILURE_COUNTER)
                    .description("Failed outbox sends, by exception class")
                    .tag("service", SERVICE_ID)
                    .tag("exception", exceptionClass)
                    .register(meters)
                    .increment();
        }
    }

    /** Operator parks happen outside the app; count each one once (this replica holds the relay lock). */
    private void countOperatorParks() {
        for (OutboxEventJpaEntity parked : outbox.findUncountedParks()) {
            parked.markParkCounted();
            countParked(OPERATOR_PARK);
            log.warn("Outbox event {} to {} was parked by an operator", parked.getEventId(), parked.getTopic());
        }
    }

    private void countParked(String exceptionClass) {
        if (meters != null) {
            Counter.builder(PARKED_COUNTER)
                    .description("Outbox rows parked (payload error, or OperatorPark), one increment per row")
                    .tag("service", SERVICE_ID)
                    .tag("exception", exceptionClass)
                    .register(meters)
                    .increment();
        }
    }

    /** The only errors that park a row automatically (ADR-021 decision 4). */
    static boolean isPayloadError(Throwable cause) {
        return cause instanceof RecordTooLargeException
                || cause instanceof SerializationException
                || cause instanceof InvalidTopicException;
    }

    private static Throwable rootCause(Throwable e) {
        Throwable current = e;
        while ((current instanceof ExecutionException || current.getClass().getName().startsWith("org.springframework.kafka"))
                && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    public int purgePublished() {
        Integer deleted = transactions.execute(status -> outbox.deletePublishedBefore(clock.instant().minus(retention)));
        return deleted == null ? 0 : deleted;
    }

    static ProducerRecord<String, String> toRecord(OutboxEventJpaEntity row) {
        ProducerRecord<String, String> record = new ProducerRecord<>(row.getTopic(), row.getAggregateId(), row.getPayload());
        record.headers().add("eventType", row.getEventType().getBytes(StandardCharsets.UTF_8));
        record.headers().add("eventId", row.getEventId().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("correlationId", row.getCorrelationId().getBytes(StandardCharsets.UTF_8));
        if (!row.getCorrelationId().startsWith(BACKFILL_CORRELATION_PREFIX)) {
            // Consent events are raised only by FAPI requests, whose interaction id is the correlation id.
            record.headers().add("x-fapi-interaction-id", row.getCorrelationId().getBytes(StandardCharsets.UTF_8));
        }
        if (row.getTraceparent() != null) {
            record.headers().add("traceparent", row.getTraceparent().getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }
}
