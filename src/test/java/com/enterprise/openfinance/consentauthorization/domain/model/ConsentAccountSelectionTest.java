package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.exception.AccountDirectoryUnavailableException;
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
 * The consent is bound to the accounts the PSU selects when authorizing, never
 * to what the TPP requested. Customer CUST-1 holds ACC-1 and ACC-2; CUST-2
 * holds ACC-9.
 */
class ConsentAccountSelectionTest {

    private static final Instant NOW = Instant.parse("2026-10-08T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant AT = NOW.plusSeconds(30);
    private static final Map<String, String> HOLDER = Map.of("ACC-1", "CUST-1", "ACC-2", "CUST-1", "ACC-9", "CUST-2");
    private static final AccountOwnershipPort DIRECTORY =
            (customerId, accountId) -> customerId.equals(HOLDER.get(accountId));

    @Test
    void bindsExactlyThePsuSelectionAndNotTheRestOfTheRequest() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of("ACC-1", "ACC-2"));

        consent.authorize(Set.of(" ACC-2 "), DIRECTORY, AT);

        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(consent.getAccountIds()).containsExactly("ACC-2");
        assertThat(consent.getRequestedAccountIds()).containsExactlyInAnyOrder("ACC-1", "ACC-2");
        assertThat(consent.getAuthorizedAt()).isEqualTo(AT);
    }

    @Test
    void aVictimsAccountListedByTheTppCannotBeBoundEvenIfThePsuSelectsIt() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of("ACC-1", "ACC-9"));

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1", "ACC-9"), DIRECTORY, AT))
                .isInstanceOf(AccountSelectionNotPermittedException.class)
                .hasMessage("a selected account is not held by the customer");
        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.PENDING);
        assertThat(consent.getAccountIds()).isEmpty();
    }

    @Test
    void theSelectionMustBeASubsetOfTheTppRequest() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of("ACC-1"));

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1", "ACC-2"), DIRECTORY, AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("selected accounts must be among those requested by the participant");
        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.PENDING);
    }

    @Test
    void accountReadingScopesNeedAtLeastOneSelectedAccount() {
        Consent consent = create(Set.of("ReadBalances"), Set.of());

        assertThatThrownBy(() -> consent.authorize(Set.of(), DIRECTORY, AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("select at least one account to authorize this consent");
    }

    @Test
    void aTppRequestOfAccountsNeedsANonEmptySelectionWhateverTheScope() {
        Consent consent = create(Set.of("InitiatePayments"), Set.of("ACC-1"));

        assertThatThrownBy(() -> consent.authorize(Set.of(), DIRECTORY, AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("select at least one account to authorize this consent");
    }

    @Test
    void aConsentWithoutAccountScopesOrRequestIsAuthorizedWithNoAccountAccess() {
        Consent consent = create(Set.of("InitiatePayments"), Set.of());

        consent.authorize(Set.of(), (customerId, accountId) -> {
            throw new AssertionError("no ownership lookup without a selection");
        }, AT);

        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(consent.getAccountIds()).isEmpty();
        assertThat(consent.readsAccounts()).isFalse();
    }

    @Test
    void withoutATppRequestThePsuMaySelectAnyOfTheirOwnAccounts() {
        Consent consent = create(Set.of("ReadTransactions"), Set.of());

        consent.authorize(Set.of("ACC-1", "ACC-2"), DIRECTORY, AT);

        assertThat(consent.getAccountIds()).containsExactlyInAnyOrder("ACC-1", "ACC-2");
    }

    @Test
    void readMetadataAndReadPartiesAreAccountReadingScopes() {
        assertThat(create(Set.of("ReadMetadata"), Set.of()).readsAccounts()).isTrue();
        assertThat(create(Set.of("ReadParties"), Set.of()).readsAccounts()).isTrue();
        assertThat(create(Set.of("ReadProducts", "ReadAtms"), Set.of()).readsAccounts()).isFalse();
    }

    @Test
    void ownershipThatCannotBeEstablishedFailsClosed() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of("ACC-1"));

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1"), (customerId, accountId) -> {
            throw new AccountDirectoryUnavailableException("directory down");
        }, AT)).isInstanceOf(AccountDirectoryUnavailableException.class);
        assertThat(consent.getStatus()).isEqualTo(ConsentStatus.PENDING);
        assertThat(consent.getAccountIds()).isEmpty();
    }

    @Test
    void repeatingTheSameSelectionIsANoOpAndADifferentOneIsRejected() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of("ACC-1", "ACC-2"));
        consent.authorize(Set.of("ACC-1"), DIRECTORY, AT);

        consent.authorize(Set.of("ACC-1"), DIRECTORY, AT.plusSeconds(60));
        assertThat(consent.getAuthorizedAt()).isEqualTo(AT);

        assertThatThrownBy(() -> consent.authorize(Set.of("ACC-1", "ACC-2"), DIRECTORY, AT.plusSeconds(90)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("consent is already authorized; its accounts cannot be changed");
        assertThat(consent.getAccountIds()).containsExactly("ACC-1");
    }

    @Test
    void aSelectionIsValidatedLikeARequest() {
        Consent consent = create(Set.of("ReadAccounts"), Set.of());

        assertThatThrownBy(() -> consent.authorize(Set.of(" "), DIRECTORY, AT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("accountId cannot be blank");
    }

    private static Consent create(Set<String> scopes, Set<String> requested) {
        return Consent.create(new CreateConsentCommand("CUST-1", "TPP-1", scopes, requested, "PFM", NOW.plusSeconds(3600)), CLOCK);
    }
}
