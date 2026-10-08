package com.enterprise.openfinance.consentauthorization.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsentAccessTest {

    private static final Instant NOW = Instant.parse("2026-02-09T10:00:00Z");
    private static final Consent CONSENT = Consent.restore(
            "CONSENT-1", "CUST-1", "TPP-1", Set.of("READACCOUNTS"), Set.of(), "PFM",
            NOW, NOW.plusSeconds(600), ConsentStatus.PENDING, null, null, null, 0L);

    @Test
    void owningTppCanViewAndRevokeButNotAuthorize() {
        ConsentParty tpp = ConsentParty.thirdParty("TPP-1");

        assertThat(CONSENT.isVisibleTo(tpp)).isTrue();
        assertThat(CONSENT.isRevocableBy(tpp)).isTrue();
        assertThat(CONSENT.isAuthorizableBy(tpp)).isFalse();
    }

    @Test
    void foreignTppCanNeitherViewNorRevoke() {
        ConsentParty foreign = ConsentParty.thirdParty("TPP-2");

        assertThat(CONSENT.isVisibleTo(foreign)).isFalse();
        assertThat(CONSENT.isRevocableBy(foreign)).isFalse();
    }

    @Test
    void owningPsuCanViewAuthorizeAndRevoke() {
        ConsentParty psu = ConsentParty.customer("CUST-1");

        assertThat(CONSENT.isVisibleTo(psu)).isTrue();
        assertThat(CONSENT.isAuthorizableBy(psu)).isTrue();
        assertThat(CONSENT.isRevocableBy(psu)).isTrue();
    }

    @Test
    void foreignPsuCannotAuthorize() {
        ConsentParty foreign = ConsentParty.customer("CUST-2");

        assertThat(CONSENT.isVisibleTo(foreign)).isFalse();
        assertThat(CONSENT.isAuthorizableBy(foreign)).isFalse();
    }

    @Test
    void internalServiceCanOnlyRead() {
        ConsentParty service = ConsentParty.internalService("svc-of-retail-data");

        assertThat(CONSENT.isVisibleTo(service)).isTrue();
        assertThat(CONSENT.isRevocableBy(service)).isFalse();
        assertThat(CONSENT.isAuthorizableBy(service)).isFalse();
    }

    @Test
    void tppMayOnlyCreateConsentsInItsOwnName() {
        assertThat(ConsentParty.thirdParty("TPP-1").mayCreateFor("TPP-1", "CUST-9")).isTrue();
        assertThat(ConsentParty.thirdParty("TPP-1").mayCreateFor("TPP-2", "CUST-9")).isFalse();
        assertThat(ConsentParty.customer("CUST-1").mayCreateFor("TPP-1", "CUST-1")).isFalse();
        assertThat(ConsentParty.internalService("svc-x").mayCreateFor("svc-x", "CUST-1")).isFalse();
    }

    @Test
    void tppActingForAPsuMustMatchTheConsentCustomer() {
        ConsentParty tppForPsu = new ConsentParty("TPP-1", "CUST-1", false);

        assertThat(tppForPsu.mayCreateFor("TPP-1", "CUST-1")).isTrue();
        assertThat(tppForPsu.mayCreateFor("TPP-1", "CUST-2")).isFalse();
        assertThat(tppForPsu.mayListConsentsOf("CUST-1")).isTrue();
        assertThat(ConsentParty.customer("CUST-1").mayListConsentsOf("CUST-2")).isFalse();
    }

    @Test
    void partyNeedsAnIdentity() {
        assertThatThrownBy(() -> new ConsentParty(" ", null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a consent party needs a participant or customer id");
    }
}
