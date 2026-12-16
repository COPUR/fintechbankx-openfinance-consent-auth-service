package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.config.ConsentQueryBudgetProperties;
import com.enterprise.openfinance.consentauthorization.infrastructure.persistence.InMemoryConsentStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentQueryBudgetTest {

    private static final Instant CREATED = Instant.parse("2026-10-01T09:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");
    private static final AccountOwnershipPort OWNED = (customerId, accountId) -> true;

    @Test
    void propertiesClampDefaultLimitToMaxLimitAndExposeKillSwitch() {
        ConsentQueryBudgetProperties properties = new ConsentQueryBudgetProperties();
        properties.setBoundedListEnabled(true);
        properties.setDefaultLimit(300);
        properties.setMaxLimit(120);
        properties.setMaxSqlStatements(20);
        properties.setMaxInlineExpiries(4);
        properties.setMaxListLatencyMs(400L);

        ConsentQueryBudget bounded = properties.toBudget();
        assertThat(bounded.defaultLimit()).isEqualTo(120);
        assertThat(bounded.effectiveListLimit()).isEqualTo(120);
        assertThat(bounded.maxSqlStatements()).isEqualTo(20);
        assertThat(bounded.maxInlineExpiries()).isEqualTo(4);
        assertThat(bounded.maxListLatencyMs()).isEqualTo(400L);
        assertThat(properties.isBoundedListEnabled()).isTrue();

        properties.setBoundedListEnabled(false);
        properties.setDefaultLimit(25);
        assertThat(properties.getDefaultLimit()).isEqualTo(25);
        assertThat(properties.getMaxLimit()).isEqualTo(120);
        assertThat(properties.getMaxSqlStatements()).isEqualTo(20);
        assertThat(properties.getMaxInlineExpiries()).isEqualTo(4);
        assertThat(properties.getMaxListLatencyMs()).isEqualTo(400L);
        assertThat(properties.toBudget().effectiveListLimit()).isEqualTo(120);
    }

    @Test
    void inlineExpiryPersistenceIsCappedWhileReturningExpiredStatusInMemory() {
        InMemoryConsentStore backing = new InMemoryConsentStore();
        AtomicInteger expirySaves = new AtomicInteger();
        ConsentStore store = new ConsentStore() {
            @Override
            public Consent save(Consent consent) {
                expirySaves.incrementAndGet();
                return backing.save(consent);
            }

            @Override
            public java.util.Optional<Consent> findById(String consentId) {
                return backing.findById(consentId);
            }

            @Override
            public List<Consent> findByCustomerId(String customerId) {
                return backing.findByCustomerId(customerId);
            }

            @Override
            public List<Consent> findByCustomerId(String customerId, int limit) {
                return backing.findByCustomerId(customerId, limit);
            }

            @Override
            public List<Consent> lockDueForExpiry(Instant now, int limit) {
                return backing.lockDueForExpiry(now, limit);
            }
        };

        for (int i = 0; i < 6; i++) {
            Clock itemClock = Clock.fixed(CREATED.plusSeconds(i), ZoneOffset.UTC);
            backing.save(Consent.create(new CreateConsentCommand(
                    "CUST-CAP", "TPP-1", Set.of("ReadAccounts"), Set.of(), "Test", NOW.minusSeconds(10)), itemClock));
        }

        List<ConsentLifecycleEvent> events = new ArrayList<>();
        Clock nowClock = Clock.fixed(NOW, ZoneOffset.UTC);
        ConsentQueryBudget budget = new ConsentQueryBudget(true, 4, 10, 25, 2, 500L);
        ConsentManagementService service = new ConsentManagementService(
                store, events::add, OWNED, nowClock, new ConsentExpiryService(store, events::add, nowClock), budget);

        List<Consent> listed = service.listConsentsByCustomer("CUST-CAP");

        assertThat(listed).hasSize(4);
        assertThat(listed).allSatisfy(c -> assertThat(c.getStatus()).isEqualTo(ConsentStatus.EXPIRED));
        assertThat(expirySaves.get()).isEqualTo(2);
        assertThat(events).hasSize(2);
    }
}
