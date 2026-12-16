package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileType;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodAlignment;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodType;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodicLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract test linking {@link ConsentEventEnvelopeFactory} and {@link OutboxRelay#toRecord}
 * directly to the published AsyncAPI 3.0.0 contract in
 * {@code api/asyncapi/svc-of-consent-authorization.yaml} and {@code api/asyncapi/common/event-envelope.yaml}.
 */
class ConsentAsyncApiContractTest {

    private static final Instant CREATED = Instant.parse("2026-03-01T08:00:00Z");
    private static final Instant AUTHORIZED = Instant.parse("2026-03-01T08:05:00Z");
    private static final Instant REVOKED = Instant.parse("2026-03-01T09:00:00Z");
    private static final Instant EXPIRED = Instant.parse("2026-03-02T08:00:00Z");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    private final ObjectMapper json = new ObjectMapper();
    private final ConsentEventEnvelopeFactory factory = new ConsentEventEnvelopeFactory(json);

    @Test
    @SuppressWarnings("unchecked")
    void allConsentLifecycleEventsAndKafkaHeadersMatchAsyncApi30Contract() throws Exception {
        Map<String, Object> spec = loadYaml(Path.of("api/asyncapi/svc-of-consent-authorization.yaml"));
        Map<String, Object> common = loadYaml(Path.of("api/asyncapi/common/event-envelope.yaml"));

        assertThat(spec.get("asyncapi")).isEqualTo("3.0.0");

        Map<String, Object> info = (Map<String, Object>) spec.get("info");
        String expectedProducer = (String) info.get("x-service-id");
        assertThat(expectedProducer).isEqualTo(ConsentEventEnvelopeFactory.PRODUCER);

        Map<String, Object> channels = (Map<String, Object>) spec.get("channels");
        Map<String, Object> consentChannel = (Map<String, Object>) channels.get("consent");
        String expectedTopic = (String) consentChannel.get("address");
        assertThat(expectedTopic).isEqualTo(ConsentEventEnvelopeFactory.TOPIC);

        Map<String, Object> components = (Map<String, Object>) spec.get("components");
        Map<String, Object> messages = (Map<String, Object>) components.get("messages");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        Map<String, Object> factSchema = (Map<String, Object>) schemas.get("ConsentFactData");
        List<String> requiredFactFields = (List<String>) factSchema.get("required");

        Map<String, Object> envelopeSchema = (Map<String, Object>) common.get("EventEnvelope");
        List<String> requiredEnvelopeFields = (List<String>) envelopeSchema.get("required");
        Map<String, Object> headersSchema = (Map<String, Object>) common.get("EventHeaders");
        List<String> requiredHeaders = (List<String>) headersSchema.get("required");
        Map<String, Object> headerProps = (Map<String, Object>) headersSchema.get("properties");

        Map<ConsentEventType, MessageExpectation> expectations = Map.of(
                ConsentEventType.CREATED, new MessageExpectation("ConsentCreated", sampleConsent(ConsentStatus.PENDING, null, null)),
                ConsentEventType.AUTHORIZED, new MessageExpectation("ConsentAuthorized", sampleConsent(ConsentStatus.AUTHORIZED, AUTHORIZED, null)),
                ConsentEventType.REVOKED, new MessageExpectation("ConsentRevoked", sampleConsent(ConsentStatus.REVOKED, AUTHORIZED, REVOKED)),
                ConsentEventType.EXPIRED, new MessageExpectation("ConsentExpired", sampleConsent(ConsentStatus.EXPIRED, AUTHORIZED, null))
        );

        assertThat(expectations.keySet()).containsExactlyInAnyOrder(ConsentEventType.values());

        for (Map.Entry<ConsentEventType, MessageExpectation> entry : expectations.entrySet()) {
            ConsentEventType type = entry.getKey();
            MessageExpectation expected = entry.getValue();

            Map<String, Object> messageSpec = (Map<String, Object>) messages.get(expected.messageKey());
            assertThat(messageSpec).as("AsyncAPI message %s exists", expected.messageKey()).isNotNull();
            assertThat(messageSpec.get("title")).isEqualTo(ConsentEventEnvelopeFactory.eventType(type));

            Map<String, Object> messagePayload = (Map<String, Object>) messageSpec.get("payload");
            List<Map<String, Object>> payloadAllOf = (List<Map<String, Object>>) messagePayload.get("allOf");
            Map<String, Object> payloadOverrides = (Map<String, Object>) payloadAllOf.get(1).get("properties");
            String expectedStatus = (String) ((Map<String, Object>) ((Map<String, Object>) ((List<Map<String, Object>>) ((Map<String, Object>) payloadOverrides.get("data")).get("allOf")).get(1).get("properties")).get("status")).get("const");

            Instant occurredAt = type == ConsentEventType.EXPIRED ? EXPIRED : CREATED.plusSeconds(60);
            ConsentLifecycleEvent lifecycleEvent = ConsentLifecycleEvent.from(expected.consent(), type, occurredAt);
            OutboxEventJpaEntity row = factory.toOutboxRow(lifecycleEvent, "fapi-corr-123", "cause-99")
                    .withTraceparent(TRACEPARENT);
            ProducerRecord<String, String> record = OutboxRelay.toRecord(row);

            assertThat(record.topic()).isEqualTo(expectedTopic);
            assertThat(record.key()).isEqualTo(expected.consent().getConsentId());

            Map<String, String> actualHeaders = new LinkedHashMap<>();
            for (Header h : record.headers()) {
                actualHeaders.put(h.key(), new String(h.value(), StandardCharsets.UTF_8));
            }
            for (String requiredHeader : requiredHeaders) {
                assertThat(actualHeaders).as("%s required header %s", type, requiredHeader).containsKey(requiredHeader);
            }
            assertThat(actualHeaders.get("eventType")).isEqualTo(ConsentEventEnvelopeFactory.eventType(type));
            assertThat(UUID.fromString(actualHeaders.get("eventId"))).isEqualTo(lifecycleEvent.eventId());
            assertThat(actualHeaders.get("correlationId")).isEqualTo("fapi-corr-123");
            assertThat(actualHeaders.get("x-fapi-interaction-id")).isEqualTo("fapi-corr-123");
            assertThat(actualHeaders.get("traceparent")).isEqualTo(TRACEPARENT);
            assertThat(headerProps).containsKeys("x-fapi-interaction-id", "traceparent");

            JsonNode envelope = json.readTree(record.value());
            for (String reqField : requiredEnvelopeFields) {
                assertThat(envelope.has(reqField)).as("%s envelope field %s", type, reqField).isTrue();
            }
            assertThat(envelope.path("producer").asText()).isEqualTo(expectedProducer);
            assertThat(envelope.path("eventType").asText()).isEqualTo(ConsentEventEnvelopeFactory.eventType(type));
            assertThat(Instant.parse(envelope.path("occurredAt").asText())).isEqualTo(occurredAt);

            JsonNode data = envelope.path("data");
            for (String reqDataField : requiredFactFields) {
                assertThat(data.has(reqDataField)).as("%s data field %s", type, reqDataField).isTrue();
            }
            assertThat(data.path("status").asText()).isEqualTo(expectedStatus);
            assertThat(data.has("vrpControlParameters")).isTrue();
            assertThat(data.has("bulkFileDeclaration")).isFalse();
            assertThat(record.value()).doesNotContain("secret revocation text");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void bulkConsentPayloadPropertiesMatchAsyncApiFactDataSchema() throws Exception {
        Map<String, Object> spec = loadYaml(Path.of("api/asyncapi/svc-of-consent-authorization.yaml"));
        Map<String, Object> schemas = (Map<String, Object>) ((Map<String, Object>) spec.get("components")).get("schemas");
        Map<String, Object> factProps = (Map<String, Object>) ((Map<String, Object>) schemas.get("ConsentFactData")).get("properties");
        assertThat(factProps).containsKeys("bulkFileDeclaration", "vrpControlParameters", "fullBalancesGranted");

        BulkFileDeclaration bulk = new BulkFileDeclaration(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                BulkFileType.PAIN_001,
                5,
                new BigDecimal("4200.00"),
                "AED");
        Consent bulkConsent = Consent.restore("CONSENT-BULK-1", "CUST-1", "TPP-1",
                Set.of("INITIATEBULKPAYMENTS"), Set.of("ACC-1"), Set.of("ACC-1"),
                true, null, bulk, "Payroll", CREATED, EXPIRED,
                ConsentStatus.AUTHORIZED, AUTHORIZED, null, null, 1L);

        OutboxEventJpaEntity row = factory.toOutboxRow(
                ConsentLifecycleEvent.from(bulkConsent, ConsentEventType.AUTHORIZED, AUTHORIZED),
                "backfill:batch-1",
                null);
        ProducerRecord<String, String> record = OutboxRelay.toRecord(row);

        assertThat(record.headers().lastHeader("x-fapi-interaction-id"))
                .as("backfill correlation skips x-fapi-interaction-id")
                .isNull();
        JsonNode data = json.readTree(record.value()).path("data");
        assertThat(data.path("fullBalancesGranted").asBoolean()).isTrue();
        assertThat(data.path("bulkFileDeclaration").path("fileType").asText()).isEqualTo("PAIN.001");
        assertThat(data.has("vrpControlParameters")).isFalse();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadYaml(Path path) throws IOException {
        return new Yaml().load(Files.readString(path));
    }

    private static Consent sampleConsent(ConsentStatus status, Instant authorizedAt, Instant revokedAt) {
        VrpControlParameters vrp = new VrpControlParameters(
                new BigDecimal("500.00"),
                "AED",
                List.of(new VrpPeriodicLimit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, new BigDecimal("2500.00"))),
                CREATED,
                EXPIRED);
        return Consent.restore(
                "CONSENT-CONTRACT-1",
                "CUST-CONTRACT-1",
                "TPP-CONTRACT-1",
                Set.of("INITIATEVRP"),
                Set.of("ACC-1"),
                Set.of("ACC-1"),
                false,
                vrp,
                null,
                "Sweep",
                CREATED,
                EXPIRED,
                status,
                authorizedAt,
                revokedAt,
                status == ConsentStatus.REVOKED ? "secret revocation text" : null,
                status == ConsentStatus.PENDING ? 0L : 1L);
    }

    private record MessageExpectation(String messageKey, Consent consent) {}
}
