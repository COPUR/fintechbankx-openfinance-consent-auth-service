package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface SpringDataOutboxRepository extends JpaRepository<OutboxEventJpaEntity, UUID> {

    /**
     * Takes the cluster-wide relay lock for the current transaction. Only one
     * replica relays at a time, which keeps each aggregate's events in order.
     */
    @Query(value = "select pg_try_advisory_xact_lock(:key)", nativeQuery = true)
    boolean tryRelayLock(@Param("key") long key);

    /**
     * Pending rows in insertion order, skipping every row whose consent has an earlier
     * PARKED row, so one consent's events are never published out of order and other
     * consents are not held up.
     */
    @Query(value = """
        select * from outbox_event o
        where o.status = 'PENDING'
          and not exists (
                select 1 from outbox_event e
                where e.aggregate_id = o.aggregate_id
                  and e.created_seq < o.created_seq
                  and e.status = 'PARKED')
        order by o.created_seq
        limit :batchSize
        """, nativeQuery = true)
    List<OutboxEventJpaEntity> findRelayableBatch(@Param("batchSize") int batchSize);

    /** Parked rows not yet counted in outbox_parked_events_total: operator parks done outside the app. */
    @Query("select e from OutboxEventJpaEntity e where e.status = 'PARKED' and e.parkCounted = false")
    List<OutboxEventJpaEntity> findUncountedParks();

    @Modifying
    @Query("delete from OutboxEventJpaEntity e where e.publishedAt < :before")
    int deletePublishedBefore(@Param("before") Instant before);

    long countByPublishedAtIsNull();

    long countByStatus(String status);

    /**
     * When the oldest still-pending row was written to the outbox (null when none is
     * pending). enqueued_at, not occurred_at: backfilled rows carry the monolith's
     * historical event time.
     */
    @Query("select min(e.enqueuedAt) from OutboxEventJpaEntity e where e.status = 'PENDING'")
    Instant oldestPendingEnqueuedAt();
}
