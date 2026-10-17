package com.enterprise.openfinance.consentauthorization.domain.event;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentLifecycleEventTest {

    private static final Instant CREATED = Instant.parse("2026-02-09T10:00:00Z");

    @Test
    void shouldCarryContractFactsAndTheAggregateVersion() {
        Consent consent = Consent.restore(
                "CONSENT-7", "CUST-7", "TPP-7",
                Set.of("READBALANCES", "READACCOUNTS"), Set.of(), Set.of("ACC-2", "ACC-1"), "PFM",
                CREATED, CREATED.plusSeconds(3600),
                ConsentStatus.REVOKED, CREATED.plusSeconds(60), CREATED.plusSeconds(120), "customer request", 2L);

        ConsentLifecycleEvent event = ConsentLifecycleEvent.from(consent, ConsentEventType.REVOKED, CREATED.plusSeconds(120));

        assertThat(event.consentId()).isEqualTo("CONSENT-7");
        assertThat(event.scopes()).containsExactly("READACCOUNTS", "READBALANCES");
        assertThat(event.accountIds()).containsExactly("ACC-1", "ACC-2");
        assertThat(event.purpose()).isEqualTo("PFM");
        assertThat(event.status()).isEqualTo(ConsentStatus.REVOKED);
        assertThat(event.aggregateVersion()).isEqualTo(2L);
        assertThat(event.expiresAt()).isEqualTo(CREATED.plusSeconds(3600));
        assertThat(event.revokedAt()).isEqualTo(CREATED.plusSeconds(120));
    }

    @Test
    void shouldCarryThePersistedFullBalancesGrantAndDefaultToMasked() {
        Consent granted = Consent.restore(
                "CONSENT-9", "CUST-9", "TPP-9", Set.of("READBALANCES"), Set.of(), Set.of("ACC-1"), true, "Treasury",
                CREATED, CREATED.plusSeconds(3600), ConsentStatus.AUTHORIZED, CREATED, null, null, 1L);
        Consent masked = Consent.restore(
                "CONSENT-10", "CUST-10", "TPP-10", Set.of("READBALANCES"), Set.of(), Set.of("ACC-1"), "Treasury",
                CREATED, CREATED.plusSeconds(3600), ConsentStatus.AUTHORIZED, CREATED, null, null, 1L);

        assertThat(ConsentLifecycleEvent.from(granted, ConsentEventType.AUTHORIZED, CREATED).fullBalancesGranted()).isTrue();
        assertThat(ConsentLifecycleEvent.from(masked, ConsentEventType.AUTHORIZED, CREATED).fullBalancesGranted()).isFalse();
    }

    @Test
    void shouldDeriveTheSameEventIdForTheSameConsentTransitionAndVersion() {
        Consent consent = Consent.restore(
                "CONSENT-8", "CUST-8", "TPP-8", Set.of("READACCOUNTS"), Set.of(), Set.of(), "PFM",
                CREATED, CREATED.plusSeconds(3600), ConsentStatus.AUTHORIZED, CREATED, null, null, 1L);

        ConsentLifecycleEvent first = ConsentLifecycleEvent.from(consent, ConsentEventType.AUTHORIZED, CREATED);
        ConsentLifecycleEvent replay = ConsentLifecycleEvent.from(consent, ConsentEventType.AUTHORIZED, CREATED.plusSeconds(5));
        ConsentLifecycleEvent created = ConsentLifecycleEvent.from(consent, ConsentEventType.CREATED, CREATED);

        assertThat(replay.eventId()).isEqualTo(first.eventId());
        assertThat(created.eventId()).isNotEqualTo(first.eventId());
    }
}
