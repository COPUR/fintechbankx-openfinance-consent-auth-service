package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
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

/**
 * Relays committed outbox rows to Kafka in insertion order.
 *
 * <p>One replica relays at a time (Postgres advisory lock), so the service can
 * scale out without reordering a consent's events. Consumers de-duplicate on
 * eventId, which makes the at-least-once delivery safe.
 *
 * <p>Failures never stall other consents:
 * <ul>
 *   <li>non-retryable (record too large, serialization, invalid topic, topic
 *       authorization): the row is PARKED at once;</li>
 *   <li>retryable (broker unavailable, timeouts, anything else): the row is retried
 *       with exponential backoff and PARKED only after {@code parkAfter} (24 h) of
 *       continuous failure, so a broker outage never strands rows in manual replay.
 *       After {@value #MAX_CONSECUTIVE_RETRYABLE_FAILURES} retryable failures in a row
 *       the run stops (the broker is probably down).</li>
 * </ul>
 * While a consent has a parked row or a row waiting for its retry, its later rows
 * are held back (per-consent order); other consents' rows keep flowing. Parked rows
 * are counted by the {@code outbox.parked.events} gauge and replayed by an operator.
 */
public class OutboxRelay {

    static final long RELAY_LOCK_KEY = 0x6F665F636F6E73L; // "of_cons"
    /** Correlation id prefix of rows enqueued by db/backfill (no FAPI interaction behind them). */
    static final String BACKFILL_CORRELATION_PREFIX = "backfill:";
    static final int MAX_CONSECUTIVE_RETRYABLE_FAILURES = 3;
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Failure policy of the relay. */
    public record RetryPolicy(Duration initialBackoff, Duration maxBackoff, Duration parkAfter) {
        public static final RetryPolicy DEFAULT = new RetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofHours(24));

        public RetryPolicy {
            if (initialBackoff.isNegative() || initialBackoff.isZero() || maxBackoff.compareTo(initialBackoff) < 0
                    || parkAfter.isNegative() || parkAfter.isZero()) {
                throw new IllegalArgumentException("outbox retry policy needs 0 < initial-backoff <= max-backoff and park-after > 0");
            }
        }

        /** initialBackoff * 2^(attempts-1), capped at maxBackoff. */
        Duration backoffAfter(int attempts) {
            Duration backoff = initialBackoff;
            for (int i = 1; i < attempts && backoff.compareTo(maxBackoff) < 0; i++) {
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

    public OutboxRelay(SpringDataOutboxRepository outbox, KafkaTemplate<String, String> kafka,
                       TransactionTemplate transactions, Clock clock, int batchSize,
                       Duration sendTimeout, Duration retention) {
        this(outbox, kafka, transactions, clock, batchSize, sendTimeout, retention, RetryPolicy.DEFAULT);
    }

    public OutboxRelay(SpringDataOutboxRepository outbox, KafkaTemplate<String, String> kafka,
                       TransactionTemplate transactions, Clock clock, int batchSize,
                       Duration sendTimeout, Duration retention, RetryPolicy retryPolicy) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.transactions = transactions;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
        this.retryPolicy = retryPolicy;
    }

    /**
     * @return number of events published in this run
     */
    public int relayOnce() {
        Integer published = transactions.execute(status -> {
            if (!outbox.tryRelayLock(RELAY_LOCK_KEY)) {
                return 0;
            }
            List<OutboxEventJpaEntity> batch = outbox.findRelayableBatch(clock.instant(), batchSize);
            Set<String> heldBack = new HashSet<>();
            int sent = 0;
            int consecutiveRetryable = 0;
            for (OutboxEventJpaEntity row : batch) {
                if (heldBack.contains(row.getAggregateId())) {
                    continue; // an earlier event of this consent failed in this run
                }
                try {
                    kafka.send(toRecord(row)).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                    row.markPublished(clock.instant());
                    sent++;
                    consecutiveRetryable = 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    retryable(row, "interrupted");
                    break;
                } catch (Exception e) {
                    heldBack.add(row.getAggregateId());
                    Throwable cause = rootCause(e);
                    if (isNonRetryable(cause)) {
                        row.markNonRetryableFailure(clock.instant(), cause.getClass().getSimpleName());
                        log.error("Outbox event {} to {} parked: {} cannot succeed on retry; later events of consent {} are held back",
                                row.getEventId(), row.getTopic(), cause.getClass().getSimpleName(), row.getAggregateId());
                        consecutiveRetryable = 0;
                    } else {
                        retryable(row, cause.getClass().getSimpleName());
                        log.warn("Outbox relay could not publish event {} to {}; retrying after backoff",
                                row.getEventId(), row.getTopic(), e);
                        if (++consecutiveRetryable >= MAX_CONSECUTIVE_RETRYABLE_FAILURES) {
                            break; // the broker is probably unavailable; try again next run
                        }
                    }
                }
            }
            return sent;
        });
        return published == null ? 0 : published;
    }

    private void retryable(OutboxEventJpaEntity row, String error) {
        Instant now = clock.instant();
        row.markRetryableFailure(now, error, retryPolicy.backoffAfter(row.getAttempts() + 1), retryPolicy.parkAfter());
        if (OutboxEventJpaEntity.STATUS_PARKED.equals(row.getStatus())) {
            log.error("Outbox event {} to {} parked after failing continuously for {}; later events of consent {} are held back",
                    row.getEventId(), row.getTopic(), retryPolicy.parkAfter(), row.getAggregateId());
        }
    }

    /** Failures that the same record will hit again however often it is retried. */
    static boolean isNonRetryable(Throwable cause) {
        return cause instanceof RecordTooLargeException
                || cause instanceof RecordBatchTooLargeException
                || cause instanceof SerializationException
                || cause instanceof InvalidTopicException
                || cause instanceof TopicAuthorizationException;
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
