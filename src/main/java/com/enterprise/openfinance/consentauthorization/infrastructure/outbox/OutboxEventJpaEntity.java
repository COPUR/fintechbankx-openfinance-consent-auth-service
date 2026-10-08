package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Row of sc_of_consent_authorization.outbox_event: one envelope waiting to be
 * relayed to Kafka. Written in the consent's transaction.
 */
@Entity
@Table(name = "outbox_event")
public class OutboxEventJpaEntity {

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "aggregate_type", nullable = false, length = 64, updatable = false)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false, length = 64, updatable = false)
    private String aggregateId;

    @Column(name = "aggregate_version", nullable = false, updatable = false)
    private long aggregateVersion;

    @Column(name = "event_type", nullable = false, length = 128, updatable = false)
    private String eventType;

    @Column(name = "topic", nullable = false, length = 249, updatable = false)
    private String topic;

    // SqlTypes.JSON maps to jsonb on PostgreSQL (validated against Flyway V2).
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, updatable = false)
    private String payload;

    @Column(name = "correlation_id", nullable = false, length = 128, updatable = false)
    private String correlationId;

    @Column(name = "traceparent", length = 55, updatable = false)
    private String traceparent;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 512)
    private String lastError;

    /** PENDING, PUBLISHED or PARKED (see V5__outbox_failure_handling.sql). */
    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "first_failed_at")
    private Instant firstFailedAt;

    @Column(name = "parked_at")
    private Instant parkedAt;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_PARKED = "PARKED";

    protected OutboxEventJpaEntity() {
    }

    public OutboxEventJpaEntity(UUID eventId, String aggregateType, String aggregateId, long aggregateVersion,
                                String eventType, String topic, String payload, String correlationId,
                                Instant occurredAt) {
        this.eventId = eventId;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.aggregateVersion = aggregateVersion;
        this.eventType = eventType;
        this.topic = topic;
        this.payload = payload;
        this.correlationId = correlationId;
        this.occurredAt = occurredAt;
    }

    public UUID getEventId() { return eventId; }
    public String getAggregateType() { return aggregateType; }
    public String getAggregateId() { return aggregateId; }
    public long getAggregateVersion() { return aggregateVersion; }
    public String getEventType() { return eventType; }
    public String getTopic() { return topic; }
    public String getPayload() { return payload; }
    public String getCorrelationId() { return correlationId; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getTraceparent() { return traceparent; }

    /** W3C trace context of the request that produced the event; null outside a traced request. */
    public OutboxEventJpaEntity withTraceparent(String value) {
        this.traceparent = value;
        return this;
    }
    public Instant getPublishedAt() { return publishedAt; }
    public int getAttempts() { return attempts; }
    public String getLastError() { return lastError; }

    public String getStatus() { return status; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getFirstFailedAt() { return firstFailedAt; }
    public Instant getParkedAt() { return parkedAt; }

    void markPublished(Instant at) {
        this.publishedAt = at;
        this.status = STATUS_PUBLISHED;
        this.attempts++;
        this.lastError = null;
        this.nextAttemptAt = null;
        this.firstFailedAt = null;
    }

    /**
     * A retryable failure (broker unavailable, timeout): retry after {@code backoff},
     * or park when the row has been failing for {@code parkAfter} without a success.
     */
    void markRetryableFailure(Instant at, String error, Duration backoff, Duration parkAfter) {
        recordFailure(at, error);
        if (!at.isBefore(firstFailedAt.plus(parkAfter))) {
            park(at);
        } else {
            this.nextAttemptAt = at.plus(backoff);
        }
    }

    /** A failure that retrying cannot fix (record too large, serialization, topic authorization). */
    void markNonRetryableFailure(Instant at, String error) {
        recordFailure(at, error);
        park(at);
    }

    private void recordFailure(Instant at, String error) {
        this.attempts++;
        this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 512));
        if (this.firstFailedAt == null) {
            this.firstFailedAt = at;
        }
    }

    private void park(Instant at) {
        this.status = STATUS_PARKED;
        this.parkedAt = at;
        this.nextAttemptAt = null;
    }
}
