package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class ConsentServiceViewTest {

    private static final Instant CREATED = Instant.parse("2026-10-01T09:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2026-10-31T09:00:00Z");

    @Test
    void authorizedConsentBeforeExpiryIsUsableWithSortedIds() {
        ConsentServiceView view = ConsentServiceView.from(consent(ConsentStatus.AUTHORIZED), EXPIRES.minusSeconds(1));

        assertThat(view.usable()).isTrue();
        assertThat(view.status()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(view.scopes()).containsExactly("READACCOUNTS", "READBALANCES");
        assertThat(view.accountIds()).containsExactly("ACC-1", "ACC-2");
        assertThat(view.expiresAt()).isEqualTo(EXPIRES);
    }

    @Test
    void authorizedConsentAtExpiryIsReportedExpiredAndNotUsable() {
        ConsentServiceView view = ConsentServiceView.from(consent(ConsentStatus.AUTHORIZED), EXPIRES);

        assertThat(view.usable()).isFalse();
        assertThat(view.status()).isEqualTo(ConsentStatus.EXPIRED);
    }

    @Test
    void revokedConsentIsNotUsable() {
        ConsentServiceView view = ConsentServiceView.from(consent(ConsentStatus.REVOKED), CREATED.plusSeconds(60));

        assertThat(view.usable()).isFalse();
        assertThat(view.status()).isEqualTo(ConsentStatus.REVOKED);
    }

    private static Consent consent(ConsentStatus status) {
        Instant authorizedAt = status == ConsentStatus.PENDING ? null : CREATED.plusSeconds(10);
        Instant revokedAt = status == ConsentStatus.REVOKED ? CREATED.plusSeconds(20) : null;
        return Consent.restore("CONSENT-1", "CUST-1", "TPP-1", Set.of("READBALANCES", "READACCOUNTS"), Set.of(),
                Set.of("ACC-2", "ACC-1"), "PFM", CREATED, EXPIRES, status, authorizedAt, revokedAt,
                revokedAt == null ? null : "customer request", 3);
    }
}
