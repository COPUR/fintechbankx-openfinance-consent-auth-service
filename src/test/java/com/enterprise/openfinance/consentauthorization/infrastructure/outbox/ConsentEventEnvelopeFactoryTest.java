package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentEventEnvelopeFactoryTest {

    private static final Instant CREATED = Instant.parse("2026-03-01T08:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final ConsentEventEnvelopeFactory factory = new ConsentEventEnvelopeFactory(json);

    @Test
    void shouldWriteTheSharedConsentContractWithoutRevocationText() throws Exception {
        Consent consent = Consent.restore("CONSENT-42", "CUST-42", "TPP-42",
                Set.of("READBALANCES", "READACCOUNTS"), Set.of(), Set.of("ACC-2", "ACC-1"), "Budgeting",
                CREATED, CREATED.plusSeconds(86_400), ConsentStatus.REVOKED,
                CREATED.plusSeconds(60), CREATED.plusSeconds(3_600), "customer moved bank, call 0501234567", 2L);
        ConsentLifecycleEvent event = ConsentLifecycleEvent.from(consent, ConsentEventType.REVOKED, CREATED.plusSeconds(3_600));

        OutboxEventJpaEntity row = factory.toOutboxRow(event, "corr-42", "cause-1");
        JsonNode envelope = json.readTree(row.getPayload());

        assertThat(row.getTopic()).isEqualTo("evt.of.consent.v1");
        assertThat(row.getEventType()).isEqualTo("OpenFinance.Consent.Revoked.v1");
        assertThat(row.getAggregateId()).isEqualTo("CONSENT-42");
        assertThat(row.getAggregateVersion()).isEqualTo(2L);
        assertThat(envelope.path("eventId").asText()).isEqualTo(event.eventId().toString());
        assertThat(envelope.path("producer").asText()).isEqualTo("svc-of-consent-authorization");
        assertThat(envelope.path("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(envelope.path("correlationId").asText()).isEqualTo("corr-42");
        assertThat(envelope.path("causationId").asText()).isEqualTo("cause-1");
        JsonNode data = envelope.path("data");
        assertThat(data.path("scopes").toString()).isEqualTo("[\"READACCOUNTS\",\"READBALANCES\"]");
        assertThat(data.path("accountIds").toString()).isEqualTo("[\"ACC-1\",\"ACC-2\"]");
        assertThat(data.path("purpose").asText()).isEqualTo("Budgeting");
        assertThat(data.path("status").asText()).isEqualTo("REVOKED");
        assertThat(data.path("expiresAt").asText()).isEqualTo("2026-03-02T08:00:00Z");
        assertThat(data.path("authorizedAt").asText()).isEqualTo("2026-03-01T08:01:00Z");
        assertThat(data.path("revokedAt").asText()).isEqualTo("2026-03-01T09:00:00Z");
        assertThat(data.path("fullBalancesGranted").isBoolean()).isTrue();
        assertThat(data.path("fullBalancesGranted").asBoolean()).as("not granted: masked").isFalse();
        assertThat(row.getPayload()).doesNotContain("0501234567").doesNotContain("revocationReason");
    }

    @Test
    void shouldPutEveryLifecycleTypeOnTheConsentAggregateTopicNamedByItsEventType() {
        for (ConsentEventType type : ConsentEventType.values()) {
            assertThat(ConsentEventEnvelopeFactory.topic(type)).as(type.name()).isEqualTo("evt.of.consent.v1");
        }
        assertThat(ConsentEventEnvelopeFactory.eventType(ConsentEventType.CREATED)).isEqualTo("OpenFinance.Consent.Created.v1");
        assertThat(ConsentEventEnvelopeFactory.eventType(ConsentEventType.REVOKED)).isEqualTo("OpenFinance.Consent.Revoked.v1");
        assertThat(ConsentEventEnvelopeFactory.eventType(ConsentEventType.AUTHORIZED)).isEqualTo("OpenFinance.Consent.Authorized.v1");
        assertThat(ConsentEventEnvelopeFactory.eventType(ConsentEventType.EXPIRED)).isEqualTo("OpenFinance.Consent.Expired.v1");
    }

    @Test
    void shouldWriteNullTimestampsForAPendingConsent() throws Exception {
        Consent consent = Consent.restore("CONSENT-43", "CUST-43", "TPP-43", Set.of("READACCOUNTS"), Set.of(), Set.of(), "PFM",
                CREATED, CREATED.plusSeconds(600), ConsentStatus.PENDING, null, null, null, 0L);
        OutboxEventJpaEntity row = factory.toOutboxRow(
                ConsentLifecycleEvent.from(consent, ConsentEventType.CREATED, CREATED), "corr", null);

        JsonNode data = json.readTree(row.getPayload()).path("data");
        assertThat(data.path("authorizedAt").isNull()).isTrue();
        assertThat(data.path("accountIds").isArray()).isTrue();
        assertThat(data.path("accountIds")).isEmpty();
        assertThat(json.readTree(row.getPayload()).path("causationId").isNull()).isTrue();
        assertThat(data.has("fullBalancesGranted")).as("always emitted").isTrue();
        assertThat(data.path("fullBalancesGranted").isBoolean()).isTrue();
        assertThat(data.path("fullBalancesGranted").asBoolean()).as("a new consent is masked").isFalse();
    }

    @Test
    void shouldPublishFullBalancesGrantedOnEveryConsentEventType() throws Exception {
        Consent consent = Consent.restore("CONSENT-44", "CUST-44", "TPP-44", Set.of("READACCOUNTS", "READBALANCES"),
                Set.of(), Set.of("ACC-1"), true, "Treasury", CREATED, CREATED.plusSeconds(600), ConsentStatus.AUTHORIZED,
                CREATED.plusSeconds(10), null, null, 1L);

        for (ConsentEventType type : ConsentEventType.values()) {
            OutboxEventJpaEntity row = factory.toOutboxRow(ConsentLifecycleEvent.from(consent, type, CREATED), "corr", null);
            JsonNode data = json.readTree(row.getPayload()).path("data");
            assertThat(data.path("fullBalancesGranted").isBoolean()).as(type.name()).isTrue();
            assertThat(data.path("fullBalancesGranted").asBoolean()).as(type.name()).isTrue();
        }
    }
}
