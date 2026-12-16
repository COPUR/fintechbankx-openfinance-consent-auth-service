package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A consent lives at most 365 days, within the 366-day retention of the evt.of.consent.v1 topic,
 * so a consumer that replays a topic from the earliest offset sees every consent
 * that can still be active. Scopes follow the data services' required scopes.
 */
class ConsentLifetimeAndScopeTest {

    private static final Instant NOW = Instant.parse("2026-10-08T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void aConsentMayLastExactlyThreeHundredSixtyFiveDays() {
        Consent consent = Consent.create(command(Set.of("ReadAccounts"), NOW.plus(Duration.ofDays(365))), CLOCK);

        assertThat(consent.getExpiresAt()).isEqualTo(Instant.parse("2027-10-08T09:00:00Z"));
    }

    @Test
    void aConsentLongerThanThreeHundredSixtyFiveDaysIsRejected() {
        Instant oneSecondTooLate = NOW.plus(Duration.ofDays(365)).plusSeconds(1);

        assertThatThrownBy(() -> Consent.create(command(Set.of("ReadAccounts"), oneSecondTooLate), CLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("expiresAt must be at most 365 days after creation");
    }

    @Test
    void readMetadataIsAcceptedBecauseBankingMetadataRequiresIt() {
        Consent consent = Consent.create(command(Set.of("ReadMetadata", "ReadParties"), NOW.plus(Duration.ofDays(30))), CLOCK);

        assertThat(consent.getScopes()).containsExactlyInAnyOrder("READMETADATA", "READPARTIES");
    }

    private static CreateConsentCommand command(Set<String> scopes, Instant expiresAt) {
        return new CreateConsentCommand("CUST-1", "TPP-1", scopes, "PFM", expiresAt);
    }
}
