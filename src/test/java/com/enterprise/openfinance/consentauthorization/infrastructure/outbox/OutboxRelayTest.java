package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.NetworkException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class OutboxRelayTest {

    private static final Instant NOW = Instant.parse("2026-10-07T12:00:00Z");

    private final SpringDataOutboxRepository outbox = mock(SpringDataOutboxRepository.class);
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final TransactionTemplate transactions = inlineTransactions();
    private final OutboxRelay relay = new OutboxRelay(outbox, kafka, transactions,
        Clock.fixed(NOW, ZoneOffset.UTC), 50, Duration.ofSeconds(1), Duration.ofDays(7));

    @Test
    void anotherReplicaHoldingTheLockMeansNothingIsSent() {
        when(outbox.tryRelayLock(anyLong())).thenReturn(false);

        assertThat(relay.relayOnce()).isZero();
        verify(outbox, never()).findRelayableBatch(NOW, 50);
        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aFailedSendHoldsBackLaterEventsOfTheSameConsent() {
        OutboxEventJpaEntity first = row("CONSENT-1");
        OutboxEventJpaEntity second = row("CONSENT-1");
        OutboxEventJpaEntity third = row("CONSENT-1");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(NOW, 50)).thenReturn(List.of(first, second, third));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null))
            .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        int sent = relay.relayOnce();

        assertThat(sent).isEqualTo(1);
        assertThat(first.getPublishedAt()).isEqualTo(NOW);
        assertThat(second.getPublishedAt()).isNull();
        assertThat(second.getAttempts()).isEqualTo(1);
        assertThat(second.getLastError()).isEqualTo("IllegalStateException");
        assertThat(second.getStatus()).isEqualTo("PENDING");
        assertThat(second.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(third.getAttempts()).as("held back behind the failed event of the same consent").isZero();
        verify(kafka, times(2)).send(any(ProducerRecord.class));
    }

    @Test
    void aPoisonRowOfOneConsentDoesNotStallTheEventsOfOtherConsents() {
        OutboxEventJpaEntity poison = row("CONSENT-POISON");
        OutboxEventJpaEntity revocationOfAnotherConsent = row("CONSENT-OTHER");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(NOW, 50)).thenReturn(List.of(poison, revocationOfAnotherConsent));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("record too large")))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        int sent = relay.relayOnce();

        assertThat(sent).isEqualTo(1);
        assertThat(poison.getPublishedAt()).isNull();
        assertThat(poison.getAttempts()).isEqualTo(1);
        assertThat(revocationOfAnotherConsent.getPublishedAt()).isEqualTo(NOW);
    }

    @Test
    void aNonRetryableFailureParksTheRowAtOnceAndHoldsBackOnlyItsConsent() {
        OutboxEventJpaEntity tooLarge = row("CONSENT-A");
        OutboxEventJpaEntity laterOfSameConsent = row("CONSENT-A");
        OutboxEventJpaEntity otherConsent = row("CONSENT-B");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(NOW, 50)).thenReturn(List.of(tooLarge, laterOfSameConsent, otherConsent));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("1.2 MB")))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(tooLarge.getStatus()).isEqualTo("PARKED");
        assertThat(tooLarge.getParkedAt()).isEqualTo(NOW);
        assertThat(tooLarge.getLastError()).isEqualTo("RecordTooLargeException");
        assertThat(laterOfSameConsent.getStatus()).isEqualTo("PENDING");
        assertThat(laterOfSameConsent.getAttempts()).isZero();
        assertThat(otherConsent.getStatus()).isEqualTo("PUBLISHED");
        verify(kafka, times(2)).send(any(ProducerRecord.class));
    }

    @Test
    void serializationAndTopicAuthorizationFailuresAreNotRetried() {
        assertThat(OutboxRelay.isNonRetryable(new SerializationException("bad"))).isTrue();
        assertThat(OutboxRelay.isNonRetryable(new TopicAuthorizationException("evt.of.consent.created.v1"))).isTrue();
        assertThat(OutboxRelay.isNonRetryable(new InvalidTopicException("bad name"))).isTrue();
        assertThat(OutboxRelay.isNonRetryable(new org.apache.kafka.common.errors.TimeoutException("no broker"))).isFalse();
        assertThat(OutboxRelay.isNonRetryable(new NetworkException("down"))).isFalse();
    }

    @Test
    void aBrokerOutageNeverParksWithin24HoursAndStopsTheRunAfterThreeFailures() {
        MutableClock clock = new MutableClock(NOW);
        OutboxRelay outageRelay = new OutboxRelay(outbox, kafka, transactions, clock, 50, Duration.ofSeconds(1),
            Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT);
        OutboxEventJpaEntity a = row("CONSENT-A");
        OutboxEventJpaEntity b = row("CONSENT-B");
        OutboxEventJpaEntity c = row("CONSENT-C");
        OutboxEventJpaEntity d = row("CONSENT-D");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(any(Instant.class), anyInt())).thenReturn(List.of(a, b, c, d));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new org.apache.kafka.common.errors.TimeoutException("no broker")));

        assertThat(outageRelay.relayOnce()).isZero();
        assertThat(d.getAttempts()).as("run stopped after three retryable failures").isZero();
        assertThat(a.getStatus()).isEqualTo("PENDING");
        assertThat(a.getFirstFailedAt()).isEqualTo(NOW);

        clock.set(NOW.plus(Duration.ofHours(23)).plusSeconds(3599));
        outageRelay.relayOnce();
        assertThat(a.getStatus()).as("23h59m59s of failure: still retrying").isEqualTo("PENDING");
        assertThat(a.getNextAttemptAt()).isEqualTo(clock.instant().plusSeconds(2));

        clock.set(NOW.plus(Duration.ofHours(24)));
        outageRelay.relayOnce();
        assertThat(a.getStatus()).as("24h of continuous failure: parked").isEqualTo("PARKED");
        assertThat(a.getAttempts()).isEqualTo(3);
    }

    @Test
    void aSuccessfulSendClearsTheFailureHistory() {
        OutboxEventJpaEntity flaky = row("CONSENT-F");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(NOW, 50)).thenReturn(List.of(flaky));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new NetworkException("blip")))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        relay.relayOnce();
        relay.relayOnce();

        assertThat(flaky.getStatus()).isEqualTo("PUBLISHED");
        assertThat(flaky.getFirstFailedAt()).isNull();
        assertThat(flaky.getNextAttemptAt()).isNull();
        assertThat(flaky.getAttempts()).isEqualTo(2);
    }

    @Test
    void backoffDoublesFromOneSecondUpToFiveMinutes() {
        OutboxRelay.RetryPolicy policy = OutboxRelay.RetryPolicy.DEFAULT;

        assertThat(policy.backoffAfter(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.backoffAfter(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.backoffAfter(9)).isEqualTo(Duration.ofSeconds(256));
        assertThat(policy.backoffAfter(10)).isEqualTo(Duration.ofMinutes(5));
        assertThat(policy.backoffAfter(500)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void retryPolicyRejectsNonsense() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new OutboxRelay.RetryPolicy(Duration.ofMinutes(5), Duration.ofSeconds(1), Duration.ofHours(24)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @Test
    void recordIsKeyedByAggregateAndCarriesTracingHeaders() {
        OutboxEventJpaEntity row = row("CONSENT-9");

        ProducerRecord<String, String> record = OutboxRelay.toRecord(row);

        assertThat(record.topic()).isEqualTo("evt.of.consent.created.v1");
        assertThat(record.key()).isEqualTo("CONSENT-9");
        assertThat(record.value()).isEqualTo("{}");
        assertThat(header(record, "eventType")).isEqualTo("OpenFinance.Consent.Created.v1");
        assertThat(header(record, "eventId")).isEqualTo(row.getEventId().toString());
        assertThat(header(record, "x-fapi-interaction-id")).isEqualTo("corr-9");
    }

    @Test
    void recordCarriesTraceparentAndOmitsTheFapiHeaderForBackfilledRows() {
        OutboxEventJpaEntity traced = row("CONSENT-7").withTraceparent("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
        OutboxEventJpaEntity backfilled = new OutboxEventJpaEntity(UUID.randomUUID(), "Consent", "CONSENT-8", 3L,
            "OpenFinance.Consent.Authorized.v1", "evt.of.consent.authorized.v1", "{}", "backfill:elms-consent", NOW);

        assertThat(header(OutboxRelay.toRecord(traced), "traceparent"))
            .isEqualTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
        ProducerRecord<String, String> record = OutboxRelay.toRecord(backfilled);
        assertThat(record.headers().lastHeader("x-fapi-interaction-id")).isNull();
        assertThat(record.headers().lastHeader("traceparent")).isNull();
        assertThat(header(record, "correlationId")).isEqualTo("backfill:elms-consent");
    }

    @Test
    void purgeDeletesRowsPublishedBeforeTheRetentionWindow() {
        when(outbox.deletePublishedBefore(NOW.minus(Duration.ofDays(7)))).thenReturn(3);

        assertThat(relay.purgePublished()).isEqualTo(3);
    }

    private static String header(ProducerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    private static OutboxEventJpaEntity row(String aggregateId) {
        return new OutboxEventJpaEntity(UUID.randomUUID(), "Consent", aggregateId, 0L,
            "OpenFinance.Consent.Created.v1", "evt.of.consent.created.v1", "{}", "corr-9", NOW);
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
