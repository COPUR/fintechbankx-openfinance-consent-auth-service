package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsentAccountBindingTest {

    private static final Instant NOW = Instant.parse("2026-02-09T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void shouldRecordTrimmedAccountIdsAsARequestNotABindingOnCreate() {
        Consent consent = Consent.create(command(Set.of(" ACC-001 ", "ACC-002")), CLOCK);

        assertThat(consent.getRequestedAccountIds()).containsExactlyInAnyOrder("ACC-001", "ACC-002");
        assertThat(consent.getAccountIds()).as("no account access until the PSU selects").isEmpty();
        assertThat(consent.getVersion()).isZero();
    }

    @Test
    void shouldDefaultToNoAccountBindingWhenAccountIdsAreOmitted() {
        Consent consent = Consent.create(new CreateConsentCommand(
                "CUST-1", "TPP-1", Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(600)), CLOCK);

        assertThat(consent.getAccountIds()).isEmpty();
    }

    @Test
    void shouldRejectBlankAccountId() {
        assertThatThrownBy(() -> Consent.create(command(Set.of("ACC-001", " ")), CLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("accountId cannot be blank");
    }

    @Test
    void shouldRejectAccountIdLongerThan64Characters() {
        String tooLong = "A".repeat(65);
        assertThatThrownBy(() -> Consent.create(command(Set.of(tooLong)), CLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("accountId must be at most 64 characters");
    }

    @Test
    void shouldRejectMoreThan100Accounts() {
        Set<String> accounts = new java.util.HashSet<>();
        for (int i = 0; i < 101; i++) {
            accounts.add("ACC-" + i);
        }
        assertThatThrownBy(() -> Consent.create(command(accounts), CLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a consent can bind at most 100 accounts");
    }

    @Test
    void shouldRestorePersistedStateIncludingAccountsAndVersion() {
        Consent restored = Consent.restore(
                "CONSENT-1", "CUST-1", "TPP-1",
                Set.of("READACCOUNTS"), Set.of(), Set.of("ACC-9"), "PFM",
                NOW, NOW.plusSeconds(600),
                ConsentStatus.AUTHORIZED, NOW.plusSeconds(10), null, null, 3L);

        assertThat(restored.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(restored.getAccountIds()).containsExactly("ACC-9");
        assertThat(restored.getAuthorizedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(restored.getVersion()).isEqualTo(3L);
    }

    @Test
    void shouldRejectRestoreWithoutIdOrStatus() {
        assertThatThrownBy(() -> Consent.restore(" ", "C", "P", Set.of("READACCOUNTS"), Set.of(), Set.of(), "PFM",
                NOW, NOW.plusSeconds(1), ConsentStatus.PENDING, null, null, null, 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("consentId is required");
        assertThatThrownBy(() -> Consent.restore("CONSENT-1", "C", "P", Set.of("READACCOUNTS"), Set.of(), Set.of(), "PFM",
                NOW, NOW.plusSeconds(1), null, null, null, null, 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("status is required");
    }

    private static CreateConsentCommand command(Set<String> accountIds) {
        return new CreateConsentCommand(
                "CUST-1", "TPP-1", Set.of("ReadAccounts"), Set.copyOf(accountIds), "PFM", NOW.plusSeconds(600));
    }
}
