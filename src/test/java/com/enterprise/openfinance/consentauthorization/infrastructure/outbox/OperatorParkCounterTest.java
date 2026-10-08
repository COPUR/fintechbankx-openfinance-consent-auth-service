package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Operator parks are counted on a schedule of their own, so also while the relay is off. */
class OperatorParkCounterTest {

    private static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");

    private final SpringDataOutboxRepository outbox = mock(SpringDataOutboxRepository.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final OperatorParkCounter counter = new OperatorParkCounter(outbox, inlineTransactions(), meters);

    @Test
    void countsEachOperatorParkOnceUnderTheRelayLock() {
        OutboxEventJpaEntity first = operatorParked("CONSENT-OP-1");
        OutboxEventJpaEntity second = operatorParked("CONSENT-OP-2");
        when(outbox.tryRelayLock(OutboxRelay.RELAY_LOCK_KEY)).thenReturn(true);
        when(outbox.findUncountedParks()).thenReturn(List.of(first, second)).thenReturn(List.of());

        assertThat(counter.countUnderRelayLock()).isEqualTo(2);
        assertThat(counter.countUnderRelayLock()).as("already counted").isZero();

        assertThat(first.isParkCounted()).isTrue();
        assertThat(second.isParkCounted()).isTrue();
        assertThat(meters.get("outbox.parked.events").tag("exception", "OperatorPark")
                .tag("service", "svc-of-consent-authorization").counter().count()).isEqualTo(2.0);
    }

    @Test
    void aReplicaWithoutTheRelayLockCountsNothing() {
        when(outbox.tryRelayLock(anyLong())).thenReturn(false);

        assertThat(counter.countUnderRelayLock()).isZero();

        verify(outbox, never()).findUncountedParks();
        assertThat(meters.find("outbox.parked.events").counters()).isEmpty();
    }

    private static OutboxEventJpaEntity operatorParked(String aggregateId) {
        OutboxEventJpaEntity row = new OutboxEventJpaEntity(UUID.randomUUID(), "Consent", aggregateId, 0L,
                "OpenFinance.Consent.Created.v1", "evt.of.consent.created.v1", "{}", "corr-op", NOW);
        ReflectionTestUtils.setField(row, "status", "PARKED");
        ReflectionTestUtils.setField(row, "parkedAt", NOW);
        ReflectionTestUtils.setField(row, "parkedReason", "park by ops: INC-7");
        return row;
    }

    private static TransactionTemplate inlineTransactions() {
        return new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(new SimpleTransactionStatus());
            }
        };
    }
}
