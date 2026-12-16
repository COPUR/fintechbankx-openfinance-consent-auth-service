package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps a consent fact to the public envelope of api/asyncapi/svc-of-consent-authorization.yaml.
 * One topic per aggregate (ADR-019): every consent event goes to evt.of.consent.v1, keyed by
 * consentId, and is named by its eventType OpenFinance.Consent.&lt;Event&gt;.v1 (envelope and
 * record header). Ids and facts only; the revocation reason text is never published.
 * The declared payment controls (vrpControlParameters, bulkFileDeclaration) are emitted
 * only when the consent has them, never as null; amounts are strings at the currency's
 * minor units, codes as published (Month, Calendar, PAIN.001).
 */
public class ConsentEventEnvelopeFactory {

    public static final String PRODUCER = "svc-of-consent-authorization";
    public static final String AGGREGATE_TYPE = "Consent";
    /** The consent aggregate topic; 6 partitions, 366-day retention (platform topic catalog). */
    public static final String TOPIC = "evt.of.consent.v1";

    private final ObjectMapper objectMapper;

    public ConsentEventEnvelopeFactory(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public OutboxEventJpaEntity toOutboxRow(ConsentLifecycleEvent event, String correlationId, String causationId) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", event.eventId().toString());
        envelope.put("eventType", eventType(event.eventType()));
        envelope.put("occurredAt", event.occurredAt().toString());
        envelope.put("aggregateId", event.consentId());
        envelope.put("aggregateVersion", event.aggregateVersion());
        envelope.put("correlationId", correlationId);
        envelope.put("causationId", causationId);
        envelope.put("producer", PRODUCER);
        envelope.put("data", data(event));

        return new OutboxEventJpaEntity(
                event.eventId(),
                AGGREGATE_TYPE,
                event.consentId(),
                event.aggregateVersion(),
                eventType(event.eventType()),
                topic(event.eventType()),
                toJson(envelope),
                correlationId,
                event.occurredAt());
    }

    /** Every event type of the consent aggregate shares its topic; the eventType names the event. */
    public static String topic(ConsentEventType type) {
        return TOPIC;
    }

    public static String eventType(ConsentEventType type) {
        String lower = type.name().toLowerCase(Locale.ROOT);
        return "OpenFinance.Consent." + Character.toUpperCase(lower.charAt(0)) + lower.substring(1) + ".v1";
    }

    private static Map<String, Object> data(ConsentLifecycleEvent event) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("consentId", event.consentId());
        data.put("participantId", event.participantId());
        data.put("customerId", event.customerId());
        data.put("scopes", event.scopes());
        data.put("accountIds", event.accountIds());
        // Always emitted; false (the default) means balances are masked.
        data.put("fullBalancesGranted", event.fullBalancesGranted());
        // Only when declared at creation; absent (not null) otherwise.
        if (event.vrpControlParameters() != null) {
            data.put("vrpControlParameters", vrpControlParameters(event.vrpControlParameters()));
        }
        if (event.bulkFileDeclaration() != null) {
            data.put("bulkFileDeclaration", bulkFileDeclaration(event.bulkFileDeclaration()));
        }
        data.put("purpose", event.purpose());
        data.put("status", event.status().name());
        data.put("expiresAt", iso(event.expiresAt()));
        data.put("createdAt", iso(event.createdAt()));
        data.put("authorizedAt", iso(event.authorizedAt()));
        data.put("revokedAt", iso(event.revokedAt()));
        return data;
    }

    private static Map<String, Object> vrpControlParameters(VrpControlParameters vrp) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("maximumIndividualAmount", vrp.maximumIndividualAmount().toPlainString());
        parameters.put("currency", vrp.currency());
        List<Map<String, Object>> limits = vrp.periodicLimits().stream().map(limit -> {
            Map<String, Object> periodic = new LinkedHashMap<>();
            periodic.put("periodType", limit.periodType().code());
            periodic.put("periodAlignment", limit.periodAlignment().code());
            periodic.put("amount", limit.amount().toPlainString());
            return periodic;
        }).toList();
        parameters.put("periodicLimits", limits);
        parameters.put("validFrom", iso(vrp.validFrom()));
        parameters.put("validTo", iso(vrp.validTo()));
        return parameters;
    }

    private static Map<String, Object> bulkFileDeclaration(BulkFileDeclaration bulk) {
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("fileHash", bulk.fileHash());
        declaration.put("fileType", bulk.fileType().code());
        declaration.put("transactionCount", bulk.transactionCount());
        declaration.put("controlSum", bulk.controlSum().toPlainString());
        declaration.put("currency", bulk.currency());
        return declaration;
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private String toJson(Map<String, Object> envelope) {
        try {
            return objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise consent event envelope", e);
        }
    }
}
