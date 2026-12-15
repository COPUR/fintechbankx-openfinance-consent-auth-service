package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Layer 1 I/O budget test (scale-testing-strategy): listing consents for a
 * high-volume customer must execute within configured row, SQL statement, and
 * latency budgets read from {@code openfinance.consent.query.*}.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "openfinance.internal.security.jwt-hmac-secret=0123456789abcdef0123456789abcdef" // gitleaks:allow (test-only HMAC fixture)
})
class CustomerConsentIoBudgetTest {

    @Autowired private ConsentStore consentStore;
    @Autowired private ConsentManagementUseCase consents;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private Environment environment;

    @Test
    void listingConsentsForHighCardinalityCustomerStaysWithinIoBudget() {
        assertThat(environment.containsProperty("openfinance.consent.query.bounded-list-enabled"))
                .as("openfinance.consent.query config must exist in application.yml")
                .isTrue();

        int defaultLimit = environment.getProperty("openfinance.consent.query.default-limit", Integer.class, 50);
        int maxSqlStatements = environment.getProperty("openfinance.consent.query.max-sql-statements", Integer.class, 25);
        long maxLatencyMs = environment.getProperty("openfinance.consent.query.max-list-latency-ms", Long.class, 500L);

        String customerId = "CUST-IO-BUDGET-1";
        Instant now = Instant.now();
        Clock pastClock = Clock.fixed(now.minus(10, ChronoUnit.DAYS), ZoneOffset.UTC);

        // Seed 150 consents (> defaultLimit): 120 active + 30 past-expiry (would cause N+1 + 30 inline writes without bounds).
        for (int i = 0; i < 150; i++) {
            Clock itemClock = Clock.fixed(pastClock.instant().plusSeconds(i), ZoneOffset.UTC);
            Instant expiresAt = (i % 5 == 0)
                    ? now.minus(1, ChronoUnit.HOURS)
                    : now.plus(30, ChronoUnit.DAYS);
            Consent consent = Consent.create(new CreateConsentCommand(
                    customerId,
                    "TPP-BUDGET-" + (i % 4),
                    Set.of("ReadAccounts", "ReadBalances"),
                    Set.of(),
                    "Budget test consent " + i,
                    expiresAt), itemClock);
            consentStore.save(consent);
        }

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();

        long startNs = System.nanoTime();
        List<Consent> listed = consents.listConsentsByCustomer(customerId);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        long preparedStatements = stats.getPrepareStatementCount();

        assertThat(listed).hasSize(defaultLimit);
        assertThat(listed)
                .as("expired consents in the bounded page still surface as EXPIRED without unbounded DB writes")
                .filteredOn(c -> c.getExpiresAt().isBefore(now))
                .allSatisfy(c -> assertThat(c.getStatus()).isEqualTo(ConsentStatus.EXPIRED));
        assertThat(preparedStatements)
                .as("listConsentsByCustomer SQL statement budget (was N+1 without @BatchSize and inline-expiry cap)")
                .isLessThanOrEqualTo(maxSqlStatements);
        assertThat(elapsedMs)
                .as("listConsentsByCustomer wall-clock latency budget (ms)")
                .isLessThanOrEqualTo(maxLatencyMs);
    }
}
