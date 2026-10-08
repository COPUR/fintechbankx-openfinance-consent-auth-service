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
     * Pending rows that are due, in insertion order, skipping every row whose consent
     * has an earlier row that is parked or waiting for a retry, so one consent's
     * events are never published out of order and other consents are not held up.
     */
    @Query(value = """
        select * from outbox_event o
        where o.status = 'PENDING'
          and (o.next_attempt_at is null or o.next_attempt_at <= :now)
          and not exists (
                select 1 from outbox_event e
                where e.aggregate_id = o.aggregate_id
                  and e.created_seq < o.created_seq
                  and (e.status = 'PARKED' or (e.status = 'PENDING' and e.next_attempt_at > :now)))
        order by o.created_seq
        limit :batchSize
        """, nativeQuery = true)
    List<OutboxEventJpaEntity> findRelayableBatch(@Param("now") Instant now, @Param("batchSize") int batchSize);

    @Modifying
    @Query("delete from OutboxEventJpaEntity e where e.publishedAt < :before")
    int deletePublishedBefore(@Param("before") Instant before);

    long countByPublishedAtIsNull();

    long countByStatus(String status);
}
