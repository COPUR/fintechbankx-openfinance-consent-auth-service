package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.CorrelationIdFilter;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Transactional outbox: writes the envelope in the caller's transaction
 * (MANDATORY), so the consent row and its event commit or roll back together.
 * {@link OutboxRelay} ships committed rows to Kafka afterwards.
 */
@Component
@ConditionalOnProperty(prefix = "openfinance.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxConsentEventAdapter implements ConsentEventPort {

    private final SpringDataOutboxRepository outbox;
    private final ConsentEventEnvelopeFactory envelopes;
    private final ObjectProvider<Tracer> tracer;

    public OutboxConsentEventAdapter(SpringDataOutboxRepository outbox,
                                     ConsentEventEnvelopeFactory envelopes,
                                     ObjectProvider<Tracer> tracer) {
        this.outbox = outbox;
        this.envelopes = envelopes;
        this.tracer = tracer;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void publish(ConsentLifecycleEvent event) {
        if (outbox.existsById(event.eventId())) {
            return; // same transition at the same version was already recorded
        }
        outbox.save(envelopes.toOutboxRow(event, currentCorrelationId(), MDC.get(CorrelationIdFilter.CAUSATION_MDC_KEY))
                .withTraceparent(currentTraceparent()));
    }

    /** W3C traceparent of the current span, so the trace continues across the broker. */
    String currentTraceparent() {
        Tracer current = tracer.getIfAvailable();
        Span span = current == null ? null : current.currentSpan();
        if (span == null) {
            return null;
        }
        TraceContext context = span.context();
        boolean sampled = Boolean.TRUE.equals(context.sampled());
        return "00-" + context.traceId() + "-" + context.spanId() + (sampled ? "-01" : "-00");
    }

    private static String currentCorrelationId() {
        String fromRequest = MDC.get(CorrelationIdFilter.MDC_KEY);
        return fromRequest != null ? fromRequest : UUID.randomUUID().toString();
    }
}
