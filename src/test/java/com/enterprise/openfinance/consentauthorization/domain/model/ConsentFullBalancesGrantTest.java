package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.exception.AccountSelectionNotPermittedException;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Balances stay masked unless the customer explicitly allows full amounts when
 * authorizing (product owner decision; fail closed: absent means masked).
 * CUST-1 holds ACC-1 and ACC-2.
 */
class ConsentFullBalancesGrantTest {

    private static final Instant NOW = Instant.parse("2026-10-17T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant AT = NOW.plusSeconds(30);
    private static final Map<String, String> HOLDER = Map.of("ACC-1", "CUST-1", "ACC-2", "CUST-1");
    private static final AccountOwnershipPort DIRECTORY =
            (customerId, accountId) -> customerId.equals(HOLDER.get(accountId));

    @Test
    void aNewConsentNeverStartsWithFullBalancesEvenWithTheReadBalancesScope() {
        Consent consent = create(Set.of("ReadAccounts", "ReadBalances"));

        assertThat(consent.isFullBalancesGranted()).isFalse();
    }

    @Test
    void thePsuGrantsFullBalancesWhenAuthorizingAConsentWithReadBalances() {
        Consent consent = create(Set.of("ReadAccounts", "ReadBalances"));

        consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT);

        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(consent.isFullBalancesGranted()).isTrue();
        assertThat(consent.getAccountIds()).containsExactly("ACC-1");
    }

    @Test
    void authorizingWithoutTheGrantKeepsBalancesMasked() {
        Consent explicitNo = create(Set.of("ReadBalances"));
        Consent omitted = create(Set.of("ReadBalances"));

        explicitNo.authorize(Set.of("ACC-1"), false, DIRECTORY, AT);
        omitted.authorize(Set.of("ACC-1"), DIRECTORY, AT);

        assertThat(explicitNo.isFullBalancesGranted()).isFalse();
        assertThat(omitted.isFullBalancesGranted()).isFalse();
        assertThat(omitted.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
    }

    @Test
    void fullBalancesWithoutTheReadBalancesScopeIsRejectedAndNothingChanges() {
        Consent consent = create(Set.of("ReadAccounts", "ReadTransactions"));

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("fullBalances requires the ReadBalances scope");
        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.PENDING);
        assertThat(consent.isFullBalancesGranted()).isFalse();
        assertThat(consent.getAccountIds()).isEmpty();
        assertThat(consent.getAuthorizedAt()).isNull();
    }

    @Test
    void declaringNoFullBalancesNeedsNoReadBalancesScope() {
        Consent consent = create(Set.of("ReadAccounts"));

        consent.authorize(Set.of("ACC-1"), false, DIRECTORY, AT);

        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(consent.isFullBalancesGranted()).isFalse();
    }

    @Test
    void repeatingTheSameAccountsAndGrantIsANoOp() {
        Consent consent = create(Set.of("ReadBalances"));
        consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT);

        consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT.plusSeconds(60));

        assertThat(consent.getAuthorizedAt()).isEqualTo(AT);
        assertThat(consent.isFullBalancesGranted()).isTrue();
    }

    @Test
    void withdrawingTheGrantOnAnAuthorizedConsentIsRejectedLikeADifferentSelection() {
        Consent consent = create(Set.of("ReadBalances"));
        consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT);

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1"), false, DIRECTORY, AT.plusSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("consent is already authorized; its full-balances grant cannot be changed");
        assertThat(consent.isFullBalancesGranted()).isTrue();
        assertThat(consent.getAuthorizedAt()).isEqualTo(AT);
    }

    @Test
    void addingTheGrantToAnAuthorizedConsentIsRejected() {
        Consent consent = create(Set.of("ReadBalances"));
        consent.authorize(Set.of("ACC-1"), DIRECTORY, AT);

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1"), true, DIRECTORY, AT.plusSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("consent is already authorized; its full-balances grant cannot be changed");
        assertThat(consent.isFullBalancesGranted()).isFalse();
    }

    @Test
    void aDifferentSelectionIsStillReportedAsAnAccountChange() {
        Consent consent = create(Set.of("ReadBalances"));
        consent.authorize(Set.of("ACC-1"), false, DIRECTORY, AT);

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-2"), true, DIRECTORY, AT.plusSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("consent is already authorized; its accounts cannot be changed");
        assertThat(consent.isFullBalancesGranted()).isFalse();
    }

    @Test
    void aFailedAuthorizationGrantsNothing() {
        Consent consent = create(Set.of("ReadBalances"));

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-9"), true, DIRECTORY, AT))
                .isInstanceOf(AccountSelectionNotPermittedException.class);
        assertThat(consent.isFullBalancesGranted()).isFalse();
        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.PENDING);
    }

    @Test
    void aRevokedOrExpiredConsentCannotBeGrantedFullBalances() {
        Consent revoked = create(Set.of("ReadBalances"));
        revoked.revoke("customer request", AT);
        Consent expired = create(Set.of("ReadBalances"));

        assertThatThrownBy(() -> revoked.authorize(Set.of("ACC-1"), true, DIRECTORY, AT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot authorize a revoked consent");
        assertThatThrownBy(() -> expired.authorize(Set.of("ACC-1"), true, DIRECTORY, NOW.plusSeconds(3600)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot authorize an expired consent");
        assertThat(revoked.isFullBalancesGranted()).isFalse();
        assertThat(expired.isFullBalancesGranted()).isFalse();
    }

    @Test
    void restoreTakesThePersistedGrant() {
        Consent granted = restore(true);
        Consent masked = restore(false);

        assertThat(granted.isFullBalancesGranted()).isTrue();
        assertThat(masked.isFullBalancesGranted()).isFalse();
        granted.authorize(Set.of("ACC-1"), true, DIRECTORY, AT);
        assertThat(granted.getAuthorizedAt()).isEqualTo(NOW);
    }

    @Test
    void restoreWithoutAGrantArgumentIsMasked() {
        Consent consent = Consent.restore("CONSENT-FB", "CUST-1", "TPP-1", Set.of("READBALANCES"), Set.of(),
                Set.of("ACC-1"), "PFM", NOW.minusSeconds(60), NOW.plusSeconds(3600), ConsentStatus.AUTHORIZED,
                NOW, null, null, 1L);

        assertThat(consent.isFullBalancesGranted()).isFalse();
    }

    private static Consent restore(boolean fullBalancesGranted) {
        return Consent.restore("CONSENT-FB", "CUST-1", "TPP-1", Set.of("READBALANCES"), Set.of(), Set.of("ACC-1"),
                fullBalancesGranted, "PFM", NOW.minusSeconds(60), NOW.plusSeconds(3600), ConsentStatus.AUTHORIZED,
                NOW, null, null, 1L);
    }

    private static Consent create(Set<String> scopes) {
        return Consent.create(new CreateConsentCommand("CUST-1", "TPP-1", scopes, Set.of(), "PFM", NOW.plusSeconds(3600)), CLOCK);
    }
}
