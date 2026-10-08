package com.enterprise.openfinance.consentauthorization.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsentAccessTest {

    private static final Instant NOW = Instant.parse("2026-02-09T10:00:00Z");
    private static final Consent CONSENT = Consent.restore(
            "CONSENT-1", "CUST-1", "TPP-1", Set.of("READACCOUNTS"), Set.of(), Set.of(), "PFM",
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
    void tppActingForAPsuMayCreateOnlyForThatPsuAndGetsNoCustomerWideRights() {
        ConsentParty tppForPsu = ConsentParty.thirdPartyForCustomer("TPP-1", "CUST-1");
        Consent ownConsent = consent("CUST-1", "TPP-1");
        Consent otherTppsConsent = consent("CUST-1", "TPP-2");

        assertThat(tppForPsu.mayCreateFor("TPP-1", "CUST-1")).isTrue();
        assertThat(tppForPsu.mayCreateFor("TPP-1", "CUST-2")).isFalse();
        assertThat(tppForPsu.mayListConsentsOf("CUST-1")).isFalse();
        assertThat(ownConsent.isVisibleTo(tppForPsu)).isTrue();
        assertThat(ownConsent.isRevocableBy(tppForPsu)).isTrue();
        assertThat(ownConsent.isAuthorizableBy(tppForPsu)).isFalse();
        assertThat(otherTppsConsent.isVisibleTo(tppForPsu)).isFalse();
        assertThat(otherTppsConsent.isRevocableBy(tppForPsu)).isFalse();
        assertThat(ConsentParty.customer("CUST-1").mayListConsentsOf("CUST-2")).isFalse();
        assertThat(ConsentParty.customer("CUST-1").mayListConsentsOf("CUST-1")).isTrue();
    }

    @Test
    void partyNeedsAnIdentity() {
        assertThatThrownBy(() -> ConsentParty.thirdParty(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a participant or service party needs a client id");
        assertThatThrownBy(() -> ConsentParty.customer("fintechbankx-web", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a customer party needs a customer id");
        assertThatThrownBy(() -> new ConsentParty(null, "TPP-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a consent party needs a kind");
    }

    private static Consent consent(String customerId, String participantId) {
        return Consent.restore("CONSENT-" + participantId, customerId, participantId, Set.of("READACCOUNTS"), Set.of(), Set.of(),
                "PFM", NOW, NOW.plusSeconds(600), ConsentStatus.PENDING, null, null, null, 0L);
    }
}
