package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

interface ConsentJpaRepository extends JpaRepository<ConsentJpaEntity, String> {

    List<ConsentJpaEntity> findByCustomerIdOrderByCreatedAtDesc(String customerId, Pageable pageable);

    /**
     * SET LOCAL lock_timeout = '2s' for the current transaction: the sweep skips locked
     * rows, so it should never wait; if it does (SKIP LOCKED lost), it fails fast.
     */
    @Query(value = "select set_config('lock_timeout', '2s', true)", nativeQuery = true)
    String limitLockWaitInThisTransaction();

    /** Due consents for the expiry sweep; SKIP LOCKED so replicas never take the same row (index ix_consents_expiry_due, V7). */
    @Query(value = """
        select * from consents
        where status in ('PENDING', 'AUTHORIZED') and expires_at <= :now
        order by expires_at
        limit :limit
        for update skip locked
        """, nativeQuery = true)
    List<ConsentJpaEntity> lockDueForExpiry(@Param("now") Instant now, @Param("limit") int limit);
}
