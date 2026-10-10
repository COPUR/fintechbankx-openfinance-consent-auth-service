package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.NetworkException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
        verify(outbox, never()).findRelayableBatch(50);
        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aPayloadErrorParksTheRowAndTheNextRowIsSent() {
        OutboxEventJpaEntity tooLarge = row("CONSENT-A");
        OutboxEventJpaEntity laterOfSameConsent = row("CONSENT-A");
        OutboxEventJpaEntity otherConsent = row("CONSENT-B");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(50)).thenReturn(List.of(tooLarge, laterOfSameConsent, otherConsent));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("1.2 MB")))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        assertThat(relay.relayOnce()).isEqualTo(1);

        assertThat(tooLarge.getStatus()).isEqualTo("PARKED");
        assertThat(tooLarge.getParkedAt()).isEqualTo(NOW);
        assertThat(tooLarge.getParkedReason()).isEqualTo("payload error: RecordTooLargeException");
        assertThat(laterOfSameConsent.getStatus()).as("held back behind its consent's parked row").isEqualTo("PENDING");
        assertThat(laterOfSameConsent.getAttempts()).isZero();
        assertThat(otherConsent.getStatus()).as("the relay continues").isEqualTo("PUBLISHED");
        assertThat(relay.isHalted()).isFalse();
        verify(kafka, times(2)).send(any(ProducerRecord.class));
    }

    @Test
    void onlyRecordTooLargeSerializationAndInvalidTopicArePayloadErrors() {
        assertThat(OutboxRelay.isPayloadError(new RecordTooLargeException("big"))).isTrue();
        assertThat(OutboxRelay.isPayloadError(new SerializationException("bad"))).isTrue();
        assertThat(OutboxRelay.isPayloadError(new InvalidTopicException("bad name"))).isTrue();
        assertThat(OutboxRelay.isPayloadError(new TopicAuthorizationException("evt.of.consent.v1"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(new SaslAuthenticationException("expired"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(new ClusterAuthorizationException("denied"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(new org.apache.kafka.common.errors.TimeoutException("no broker"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(new NetworkException("down"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(
            new org.apache.kafka.common.errors.UnknownTopicOrPartitionException("evt.of.consent.v1"))).isFalse();
        assertThat(OutboxRelay.isPayloadError(new IllegalStateException("unknown"))).isFalse();
    }

    @Test
    void anAuthErrorMarksNothingAndStopsTheBatch() {
        OutboxEventJpaEntity a = row("CONSENT-A");
        OutboxEventJpaEntity b = row("CONSENT-B");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(50)).thenReturn(List.of(a, b));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new TopicAuthorizationException("evt.of.consent.v1")));

        assertThat(relay.relayOnce()).isZero();

        for (OutboxEventJpaEntity row : List.of(a, b)) {
            assertThat(row.getStatus()).isEqualTo("PENDING");
            assertThat(row.getParkedAt()).isNull();
            assertThat(row.getParkedReason()).isNull();
            assertThat(row.getAttempts()).isZero();
            assertThat(row.getLastError()).isNull();
        }
        assertThat(relay.isHalted()).isTrue();
        verify(kafka, times(1)).send(any(ProducerRecord.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"UnknownTopicOrPartitionException", "TimeoutException"})
    void aMissingTopicOrATimeoutStopsTheBatchWithNothingMarked(String error) {
        MutableClock clock = new MutableClock(NOW);
        OutboxRelay stoppingRelay = new OutboxRelay(outbox, kafka, transactions, clock, 50, Duration.ofSeconds(1),
            Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, new SimpleMeterRegistry());
        OutboxEventJpaEntity a = row("CONSENT-A");
        OutboxEventJpaEntity b = row("CONSENT-B");
        Exception cause = error.equals("TimeoutException")
            ? new org.apache.kafka.common.errors.TimeoutException("Expiring 1 record(s)")
            : new org.apache.kafka.common.errors.UnknownTopicOrPartitionException("evt.of.consent.v1");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(anyInt())).thenReturn(List.of(a, b));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.failedFuture(cause));

        assertThat(stoppingRelay.relayOnce()).isZero();

        for (OutboxEventJpaEntity row : List.of(a, b)) {
            assertThat(row.getStatus()).isEqualTo("PENDING");
            assertThat(row.getParkedAt()).isNull();
            assertThat(row.getAttempts()).isZero();
            assertThat(row.getLastError()).isNull();
        }
        assertThat(stoppingRelay.isHalted()).as("backing off").isTrue();
        assertThat(stoppingRelay.relayOnce()).as("inside the 1 s back-off: no attempt").isZero();
        verify(kafka, times(1)).send(any(ProducerRecord.class));
    }

    @Test
    void aRetryableErrorThatPersistsPast24HoursStillDoesNotPark() {
        MutableClock clock = new MutableClock(NOW);
        OutboxRelay outageRelay = new OutboxRelay(outbox, kafka, transactions, clock, 50, Duration.ofSeconds(1),
            Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, null);
        OutboxEventJpaEntity a = row("CONSENT-A");
        OutboxEventJpaEntity b = row("CONSENT-B");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(anyInt())).thenReturn(List.of(a, b));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new org.apache.kafka.common.errors.TimeoutException("no broker")));

        for (Duration elapsed = Duration.ZERO; elapsed.compareTo(Duration.ofHours(30)) <= 0; elapsed = elapsed.plusMinutes(5)) {
            clock.set(NOW.plus(elapsed));
            outageRelay.relayOnce();
        }

        assertThat(a.getStatus()).as("30 h of broker outage: still pending").isEqualTo("PENDING");
        assertThat(a.getParkedAt()).isNull();
        assertThat(a.getAttempts()).isZero();
        assertThat(b.getAttempts()).isZero();
        assertThat(outageRelay.isHalted()).isTrue();
        verify(kafka, never()).send(org.mockito.ArgumentMatchers.argThat(
            (ProducerRecord<String, String> record) -> "CONSENT-B".equals(record.key())));
    }

    @Test
    void aProducerThatCannotBeBuiltStopsTheBatchAndTheRelayBacksOffBeforeRetrying() {
        MutableClock clock = new MutableClock(NOW);
        OutboxRelay haltingRelay = new OutboxRelay(outbox, kafka, transactions, clock, 50, Duration.ofSeconds(1),
            Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, null);
        OutboxEventJpaEntity a = row("CONSENT-A");
        OutboxEventJpaEntity b = row("CONSENT-B");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(anyInt())).thenReturn(List.of(a, b));
        when(kafka.send(any(ProducerRecord.class)))
            .thenThrow(new KafkaException("Failed to construct kafka producer", new SaslAuthenticationException("no IAM role")))
            .thenThrow(new KafkaException("Failed to construct kafka producer", new SaslAuthenticationException("no IAM role")))
            .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));

        assertThat(haltingRelay.relayOnce()).isZero();
        assertThat(a.getStatus()).isEqualTo("PENDING");
        assertThat(haltingRelay.relayOnce()).as("within the 1 s backoff: no attempt").isZero();
        verify(kafka, times(1)).send(any(ProducerRecord.class));

        clock.set(NOW.plusSeconds(1));
        assertThat(haltingRelay.relayOnce()).as("second halt").isZero();
        clock.set(NOW.plusSeconds(2));
        assertThat(haltingRelay.relayOnce()).as("backoff doubled to 2 s: still waiting").isZero();
        verify(kafka, times(2)).send(any(ProducerRecord.class));

        clock.set(NOW.plusSeconds(3));
        assertThat(haltingRelay.relayOnce()).as("producer healthy again: both consents in order").isEqualTo(2);
        assertThat(haltingRelay.isHalted()).isFalse();
    }

    @Test
    void everyFailureIsCountedByExceptionClassOnly() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxRelay countingRelay = new OutboxRelay(outbox, kafka, transactions, Clock.fixed(NOW, ZoneOffset.UTC), 50,
            Duration.ofSeconds(1), Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, meters);
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(50)).thenReturn(List.of(row("CONSENT-SECRET-1"), row("CONSENT-SECRET-2")));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("CONSENT-SECRET-1")))
            .thenReturn(CompletableFuture.failedFuture(new TopicAuthorizationException("denied")));

        countingRelay.relayOnce();

        assertThat(meters.get("outbox.send.failures").tag("exception", "RecordTooLargeException").counter().count()).isOne();
        assertThat(meters.get("outbox.send.failures").tag("exception", "TopicAuthorizationException").counter().count()).isOne();
        assertThat(meters.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
            .extracting(io.micrometer.core.instrument.Tag::getKey).containsOnly("exception", "service"));
        assertThat(meters.getMeters()).allSatisfy(meter -> assertThat(meter.getId().toString()).doesNotContain("CONSENT-SECRET"));
    }

    @Test
    void aPayloadErrorIsCountedAsAParkedEventTaggedWithItsClass() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxRelay countingRelay = new OutboxRelay(outbox, kafka, transactions, Clock.fixed(NOW, ZoneOffset.UTC), 50,
            Duration.ofSeconds(1), Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, meters);
        OutboxEventJpaEntity tooLarge = row("CONSENT-A");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findRelayableBatch(50)).thenReturn(List.of(tooLarge));
        when(kafka.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("1.2 MB")));

        countingRelay.relayOnce();

        assertThat(meters.get("outbox.parked.events").tag("exception", "RecordTooLargeException").counter().count())
            .isOne();
        assertThat(tooLarge.isParkCounted()).as("the relay's own park is counted when it parks").isTrue();
        assertThat(meters.find("outbox.parked.events").tag("exception", "OperatorPark").counter()).isNull();
    }

    @Test
    void anOperatorParkIsCountedOnceByTheRelay() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxRelay countingRelay = new OutboxRelay(outbox, kafka, transactions, Clock.fixed(NOW, ZoneOffset.UTC), 50,
            Duration.ofSeconds(1), Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, meters);
        OutboxEventJpaEntity operatorParked = row("CONSENT-OP");
        // What scripts/ops/outbox-park.sh leaves behind: PARKED with a reason, park_counted still false.
        org.springframework.test.util.ReflectionTestUtils.setField(operatorParked, "status", "PARKED");
        org.springframework.test.util.ReflectionTestUtils.setField(operatorParked, "parkedAt", NOW);
        org.springframework.test.util.ReflectionTestUtils.setField(operatorParked, "parkedReason", "park by ops: INC-1");
        when(outbox.tryRelayLock(anyLong())).thenReturn(true);
        when(outbox.findUncountedParks()).thenReturn(List.of(operatorParked)).thenReturn(List.of());

        countingRelay.relayOnce();
        countingRelay.relayOnce();

        assertThat(operatorParked.isParkCounted()).isTrue();
        assertThat(meters.get("outbox.parked.events").tag("exception", "OperatorPark").counter().count())
            .as("counted once, not on every run").isOne();
        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    @Test
    void parksAreNotCountedByAReplicaWithoutTheRelayLock() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxRelay replica = new OutboxRelay(outbox, kafka, transactions, Clock.fixed(NOW, ZoneOffset.UTC), 50,
            Duration.ofSeconds(1), Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, meters);
        when(outbox.tryRelayLock(anyLong())).thenReturn(false);

        replica.relayOnce();

        verify(outbox, never()).findUncountedParks();
        assertThat(meters.find("outbox.parked.events").counters()).isEmpty();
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
                () -> new OutboxRelay.RetryPolicy(Duration.ofMinutes(5), Duration.ofSeconds(1)))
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

        assertThat(record.topic()).isEqualTo("evt.of.consent.v1");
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
            "OpenFinance.Consent.Authorized.v1", "evt.of.consent.v1", "{}", "backfill:elms-consent", NOW);

        assertThat(header(OutboxRelay.toRecord(traced), "traceparent"))
            .isEqualTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");
        ProducerRecord<String, String> record = OutboxRelay.toRecord(backfilled);
        assertThat(record.headers().lastHeader("x-fapi-interaction-id")).isNull();
        assertThat(record.headers().lastHeader("traceparent")).isNull();
        assertThat(header(record, "correlationId")).isEqualTo("backfill:elms-consent");
    }

    @Test
    void everyConsentEventGoesToTheAggregateTopicKeyedByConsentIdWithTheRequiredTextHeaders() throws Exception {
        ConsentEventEnvelopeFactory factory = new ConsentEventEnvelopeFactory(new com.fasterxml.jackson.databind.ObjectMapper());
        com.enterprise.openfinance.consentauthorization.domain.model.Consent consent =
            com.enterprise.openfinance.consentauthorization.domain.model.Consent.restore("CONSENT-AGG", "CUST-AGG", "TPP-AGG",
                java.util.Set.of("ReadAccounts"), java.util.Set.of(), java.util.Set.of(), "PFM", NOW, NOW.plusSeconds(3_600),
                com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus.PENDING, null, null, null, 0L);
        java.util.Set<String> eventTypes = new java.util.HashSet<>();
        for (com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType type
                : com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType.values()) {
            OutboxEventJpaEntity stored = factory.toOutboxRow(
                com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent.from(consent, type, NOW),
                "corr-agg", "cause-agg");

            ProducerRecord<String, String> record = OutboxRelay.toRecord(stored);

            com.fasterxml.jackson.databind.JsonNode envelope = new com.fasterxml.jackson.databind.ObjectMapper().readTree(record.value());
            assertThat(record.topic()).as(type.name()).isEqualTo("evt.of.consent.v1");
            assertThat(record.key()).isEqualTo("CONSENT-AGG").isEqualTo(envelope.path("aggregateId").asText());
            assertThat(header(record, "eventType")).isEqualTo(envelope.path("eventType").asText());
            assertThat(header(record, "eventId")).isEqualTo(envelope.path("eventId").asText());
            assertThat(header(record, "correlationId")).isEqualTo(envelope.path("correlationId").asText()).isEqualTo("corr-agg");
            eventTypes.add(header(record, "eventType"));
        }
        assertThat(eventTypes).containsExactlyInAnyOrder("OpenFinance.Consent.Created.v1",
            "OpenFinance.Consent.Authorized.v1", "OpenFinance.Consent.Revoked.v1", "OpenFinance.Consent.Expired.v1");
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
            "OpenFinance.Consent.Created.v1", "evt.of.consent.v1", "{}", "corr-9", NOW);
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
