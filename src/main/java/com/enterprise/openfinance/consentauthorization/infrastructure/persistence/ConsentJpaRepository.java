package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

interface ConsentJpaRepository extends JpaRepository<ConsentJpaEntity, String> {

    List<ConsentJpaEntity> findByCustomerIdOrderByCreatedAtDesc(String customerId);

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
