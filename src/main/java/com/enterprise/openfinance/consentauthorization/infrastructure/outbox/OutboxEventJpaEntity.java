package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import jakarta.persistence.Column;
import org.hibernate.annotations.ColumnDefault;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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

    /** Set by the database when the row is inserted (also for rows the backfill writes). */
    @ColumnDefault("current_timestamp")
    @Column(name = "enqueued_at", nullable = false, insertable = false, updatable = false)
    private Instant enqueuedAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 512)
    private String lastError;

    /** PENDING, PUBLISHED or PARKED (see V5__outbox_failure_handling.sql). */
    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Column(name = "parked_at")
    private Instant parkedAt;

    @Column(name = "parked_reason", length = 512)
    private String parkedReason;

    /** True once this park was counted in outbox_parked_events_total (V6); reset by a replay. */
    @Column(name = "park_counted", nullable = false)
    private boolean parkCounted;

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
    public Instant getParkedAt() { return parkedAt; }
    public String getParkedReason() { return parkedReason; }
    public boolean isParkCounted() { return parkCounted; }

    void markPublished(Instant at) {
        this.publishedAt = at;
        this.status = STATUS_PUBLISHED;
        this.attempts++;
        this.lastError = null;
    }

    /**
     * A payload error (record too large, serialization, invalid topic): this record can
     * never be sent, so it is parked at once (ADR-021 decision 4). {@code error} is the
     * exception class name, never a message (messages may echo ids).
     */
    void markPayloadError(Instant at, String error) {
        this.attempts++;
        this.lastError = error;
        this.status = STATUS_PARKED;
        this.parkedAt = at;
        this.parkedReason = "payload error: " + error;
        this.parkCounted = true;
    }

    /** An operator park (scripts/ops/outbox-park.sh) has been counted by the relay. */
    void markParkCounted() {
        this.parkCounted = true;
    }
}
