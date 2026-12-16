package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsentManagementServiceTest {

    private static final Instant NOW = Instant.parse("2026-02-09T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ConsentEventPort NO_OP_EVENTS = event -> { };
    private static final AccountOwnershipPort OWNED = (customerId, accountId) -> true;

    @Test
    void shouldCreateAuthorizeAndRevokeConsent() {
        ConsentStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        CreateConsentCommand command = new CreateConsentCommand(
                "CUST-1001",
                "TPP-01",
                java.util.Set.of("read_accounts", "read_balances"),
                "Personal finance management",
                NOW.plusSeconds(3600)
        );

        Consent created = service.createConsent(command);
        assertThat(created.getConsentId()).startsWith("CONSENT-");
        assertThat(created.getStatus()).isEqualTo(ConsentStatus.PENDING);

        Optional<Consent> authorized = service.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-1")));
        assertThat(authorized).isPresent();
        assertThat(authorized.orElseThrow().getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);

        Optional<Consent> revoked = service.revokeConsent(created.getConsentId(), "Customer request");
        assertThat(revoked).isPresent();
        assertThat(revoked.orElseThrow().getStatus()).isEqualTo(ConsentStatus.REVOKED);
        assertThat(revoked.orElseThrow().getRevocationReason()).isEqualTo("Customer request");
    }

    @Test
    void shouldRecordOneFactPerStateChangeAndNoneForRepeatedCommands() {
        List<ConsentLifecycleEvent> events = new java.util.ArrayList<>();
        MutableClock clock = new MutableClock(NOW);
        ConsentManagementService service = new ConsentManagementService(new InMemoryStore(), events::add, OWNED, clock);

        Consent consent = service.createConsent(new CreateConsentCommand(
                "CUST-EV-1", "TPP-EV", Set.of("ReadAccounts"), Set.of("ACC-1"), "PFM", NOW.plusSeconds(600)));
        service.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1")));
        service.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1")));
        service.revokeConsent(consent.getConsentId(), "customer request");
        service.revokeConsent(consent.getConsentId(), "customer request");

        Consent expiring = service.createConsent(new CreateConsentCommand(
                "CUST-EV-2", "TPP-EV", Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(60)));
        clock.setInstant(NOW.plusSeconds(61));
        service.getConsent(expiring.getConsentId());
        service.getConsent(expiring.getConsentId());

        assertThat(events).extracting(ConsentLifecycleEvent::eventType).containsExactly(
                ConsentEventType.CREATED, ConsentEventType.AUTHORIZED, ConsentEventType.REVOKED,
                ConsentEventType.CREATED, ConsentEventType.EXPIRED);
        assertThat(events.get(0).accountIds()).as("created: the TPP's request is not published").isEmpty();
        assertThat(events.get(1).accountIds()).as("authorized: only the PSU selection").containsExactly("ACC-1");
        assertThat(events.get(2).status()).isEqualTo(ConsentStatus.REVOKED);
        assertThat(events.get(4).occurredAt()).isEqualTo(NOW.plusSeconds(61));
    }

    @Test
    void shouldRecordExpiryWhenAuthorizingAnExpiredConsent() {
        List<ConsentLifecycleEvent> events = new java.util.ArrayList<>();
        MutableClock clock = new MutableClock(NOW);
        ConsentManagementService service = new ConsentManagementService(new InMemoryStore(), events::add, OWNED, clock);
        Consent consent = service.createConsent(new CreateConsentCommand(
                "CUST-EV-3", "TPP-EV", Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(60)));
        clock.setInstant(NOW.plusSeconds(120));

        assertThatThrownBy(() -> service.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1"))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(events).extracting(ConsentLifecycleEvent::eventType)
                .containsExactly(ConsentEventType.CREATED, ConsentEventType.EXPIRED);
    }

    @Test
    void shouldThreadThePsuFullBalancesGrantIntoTheConsentAndItsAuthorizedFact() {
        List<ConsentLifecycleEvent> events = new java.util.ArrayList<>();
        ConsentManagementService service = new ConsentManagementService(new InMemoryStore(), events::add, OWNED, FIXED_CLOCK);
        Consent granted = service.createConsent(new CreateConsentCommand(
                "CUST-FB-1", "TPP-FB", Set.of("ReadAccounts", "ReadBalances"), "Treasury", NOW.plusSeconds(600)));
        Consent masked = service.createConsent(new CreateConsentCommand(
                "CUST-FB-2", "TPP-FB", Set.of("ReadBalances"), "Treasury", NOW.plusSeconds(600)));

        Consent authorized = service.authorizeConsent(
                new AuthorizeConsentCommand(granted.getConsentId(), Set.of("ACC-1"), true)).orElseThrow();
        service.authorizeConsent(new AuthorizeConsentCommand(granted.getConsentId(), Set.of("ACC-1"), true));
        service.authorizeConsent(new AuthorizeConsentCommand(masked.getConsentId(), Set.of("ACC-2")));

        assertThat(authorized.isFullBalancesGranted()).isTrue();
        assertThat(events).extracting(ConsentLifecycleEvent::eventType).containsExactly(
                ConsentEventType.CREATED, ConsentEventType.CREATED, ConsentEventType.AUTHORIZED, ConsentEventType.AUTHORIZED);
        assertThat(events.get(0).fullBalancesGranted()).as("created: never granted").isFalse();
        assertThat(events.get(2).fullBalancesGranted()).as("authorized with the grant").isTrue();
        assertThat(events.get(3).fullBalancesGranted()).as("authorized without the grant: masked").isFalse();
    }

    @Test
    void shouldRejectFullBalancesWithoutReadBalancesAndLeaveTheConsentPending() {
        List<ConsentLifecycleEvent> events = new java.util.ArrayList<>();
        InMemoryStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, events::add, OWNED, FIXED_CLOCK);
        Consent consent = service.createConsent(new CreateConsentCommand(
                "CUST-FB-3", "TPP-FB", Set.of("ReadAccounts"), "Treasury", NOW.plusSeconds(600)));

        assertThatThrownBy(() -> service.authorizeConsent(
                new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1"), true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("fullBalances requires the ReadBalances scope");
        Consent stored = store.findById(consent.getConsentId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(ConsentStatus.PENDING);
        assertThat(stored.isFullBalancesGranted()).isFalse();
        assertThat(events).extracting(ConsentLifecycleEvent::eventType).containsExactly(ConsentEventType.CREATED);
    }

    @Test
    void shouldDefaultTheAuthorizeCommandToMaskedBalances() {
        assertThat(new AuthorizeConsentCommand("CONSENT-1", Set.of("ACC-1")).fullBalances()).isFalse();
        assertThat(AuthorizeConsentCommand.withoutAccounts("CONSENT-1").fullBalances()).isFalse();
        assertThat(new AuthorizeConsentCommand("CONSENT-1", null, true).selectedAccountIds()).isEmpty();
    }

    @Test
    void shouldListConsentsByCustomer() {
        ConsentStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        service.createConsent(new CreateConsentCommand(
                "CUST-2001", "TPP-01", java.util.Set.of("read_accounts"), "PFM", NOW.plusSeconds(7200)));
        service.createConsent(new CreateConsentCommand(
                "CUST-2001", "TPP-02", java.util.Set.of("read_transactions"), "PFM", NOW.plusSeconds(7200)));
        service.createConsent(new CreateConsentCommand(
                "CUST-OTHER", "TPP-03", java.util.Set.of("read_accounts"), "PFM", NOW.plusSeconds(7200)));

        List<Consent> consents = service.listConsentsByCustomer("CUST-2001");
        assertThat(consents).hasSize(2);
    }

    @Test
    void shouldRejectConsentWithInvalidPermissions() {
        ConsentStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        assertThatThrownBy(() -> service.createConsent(new CreateConsentCommand(
                "CUST-3001",
                "TPP-01",
                Set.of("ReadAdminData"),
                "PFM",
                NOW.plusSeconds(7200)
        )))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid scope");
    }

    @Test
    void shouldPersistExpiredStateAndBlockAuthorization() {
        MutableClock clock = new MutableClock(NOW);
        InMemoryStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, clock);

        Consent created = service.createConsent(new CreateConsentCommand(
                "CUST-3002",
                "TPP-01",
                Set.of("ReadAccounts"),
                "PFM",
                NOW.plusSeconds(30)
        ));

        clock.setInstant(NOW.plusSeconds(31));

        assertThatThrownBy(() -> service.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");

        Consent persisted = store.findById(created.getConsentId()).orElseThrow();
        assertThat(persisted.getStatus()).isEqualTo(ConsentStatus.EXPIRED);
    }

    @Test
    void shouldPersistExpiredStateWhenReadingConsent() {
        MutableClock clock = new MutableClock(NOW);
        InMemoryStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, clock);

        Consent created = service.createConsent(new CreateConsentCommand(
                "CUST-3003",
                "TPP-01",
                Set.of("ReadAccounts"),
                "PFM",
                NOW.plusSeconds(10)
        ));

        clock.setInstant(NOW.plusSeconds(20));

        Optional<Consent> fetched = service.getConsent(created.getConsentId());
        assertThat(fetched).isPresent();
        assertThat(fetched.orElseThrow().getStatus()).isEqualTo(ConsentStatus.EXPIRED);
        assertThat(store.findById(created.getConsentId()).orElseThrow().getStatus())
                .isEqualTo(ConsentStatus.EXPIRED);
    }

    @Test
    void shouldValidateDependentScopeChecksForActiveConsent() {
        InMemoryStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        Consent consent = service.createConsent(new CreateConsentCommand(
                "CUST-3004",
                "TPP-02",
                Set.of("ReadAccounts", "ReadBalances"),
                "PFM",
                NOW.plusSeconds(7200)
        ));

        service.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1")));

        assertThat(service.hasActiveConsentForScopes(consent.getConsentId(), Set.of("read_accounts")))
                .isTrue();
        assertThat(service.hasActiveConsentForScopes(consent.getConsentId(), Set.of("read_transactions")))
                .isFalse();

        service.revokeConsent(consent.getConsentId(), "Customer requested revocation");
        assertThat(service.hasActiveConsentForScopes(consent.getConsentId(), Set.of("read_accounts")))
                .isFalse();
    }

    @Test
    void shouldReturnFalseForUnknownConsentInScopeValidation() {
        ConsentStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        assertThatCode(() -> assertThat(service.hasActiveConsentForScopes(
                "CONSENT-UNKNOWN",
                Set.of("read_accounts")
        )).isFalse()).doesNotThrowAnyException();
    }

    @Test
    void shouldReturnFalseForBlankConsentIdInScopeValidation() {
        ConsentStore store = new InMemoryStore();
        ConsentManagementService service = new ConsentManagementService(store, NO_OP_EVENTS, OWNED, FIXED_CLOCK);

        assertThat(service.hasActiveConsentForScopes(" ", Set.of("read_accounts"))).isFalse();
    }

    @Test
    void aReadThatLosesTheExpiryRaceToTheSweepReturnsTheSweptConsent() {
        Instant expiresAt = NOW.minusSeconds(60);
        Consent stale = consentAt(ConsentStatus.PENDING, expiresAt, 0);
        Consent swept = consentAt(ConsentStatus.EXPIRED, expiresAt, 1);
        List<ConsentLifecycleEvent> events = new ArrayList<>();
        ConsentStore racingStore = new InMemoryStore() {
            private int reads;

            @Override
            public Optional<Consent> findById(String consentId) {
                return Optional.of(reads++ == 0 ? stale : swept); // the sweep commits in between
            }

            @Override
            public Consent save(Consent consent) {
                throw new org.springframework.dao.OptimisticLockingFailureException("consent was changed concurrently");
            }
        };
        ConsentManagementService service = new ConsentManagementService(racingStore, events::add, OWNED, FIXED_CLOCK);

        assertThat(service.getConsent("CONSENT-RACE")).hasValueSatisfying(consent -> {
            assertThat(consent.getStatus()).isEqualTo(ConsentStatus.EXPIRED);
            assertThat(consent.getVersion()).as("the sweep's row").isEqualTo(1);
        });
        assertThat(events).as("the sweep recorded the EXPIRED fact").isEmpty();
    }

    @Test
    void aScopeCheckThatLosesTheExpiryRaceStillRefusesAConsentPastItsExpiry() {
        // Expired at 09:59:00; the check runs at 10:00:00. The first read is stale, the
        // expiry write loses the optimistic lock, and the re-read finds a row another
        // writer committed (version 1) that is still AUTHORIZED: the sweep has not
        // expired it yet, but it is past expiresAt, so it grants nothing.
        Instant expiresAt = NOW.minusSeconds(60);
        Consent stale = authorizedConsentAt(expiresAt, 0);
        Consent reRead = authorizedConsentAt(expiresAt, 1);
        List<ConsentLifecycleEvent> events = new ArrayList<>();
        int[] saves = {0};
        ConsentStore racingStore = new InMemoryStore() {
            private int reads;

            @Override
            public Optional<Consent> findById(String consentId) {
                return Optional.of(reads++ == 0 ? stale : reRead);
            }

            @Override
            public Consent save(Consent consent) {
                saves[0]++;
                throw new org.springframework.dao.OptimisticLockingFailureException("consent was changed concurrently");
            }
        };
        ConsentManagementService service = new ConsentManagementService(racingStore, events::add, OWNED, FIXED_CLOCK);
        assertThat(reRead.coversScopes(Set.of("ReadAccounts"))).as("only the expiry can refuse it").isTrue();

        assertThat(service.hasActiveConsentForScopes("CONSENT-RACE", Set.of("ReadAccounts"))).isFalse();
        assertThat(saves[0]).as("the re-read row is not written again: the sweep owns its EXPIRED fact").isEqualTo(1);
        assertThat(events).as("no EXPIRED fact from the losing read").isEmpty();
    }

    private static Consent authorizedConsentAt(Instant expiresAt, long version) {
        return Consent.restore("CONSENT-RACE", "CUST-RACE", "TPP-RACE", Set.of("READACCOUNTS"), Set.of("ACC-1"),
                Set.of("ACC-1"), "PFM", expiresAt.minusSeconds(3600), expiresAt, ConsentStatus.AUTHORIZED,
                expiresAt.minusSeconds(3000), null, null, version);
    }

    private static Consent consentAt(ConsentStatus status, Instant expiresAt, long version) {
        return Consent.restore("CONSENT-RACE", "CUST-RACE", "TPP-RACE", Set.of("ReadAccounts"), Set.of(), Set.of(),
                "PFM", expiresAt.minusSeconds(3600), expiresAt, status, null, null, null, version);
    }

    private static class InMemoryStore implements ConsentStore {
        private final ConcurrentHashMap<String, Consent> data = new ConcurrentHashMap<>();

        @Override
        public Consent save(Consent consent) {
            data.put(consent.getConsentId(), consent);
            return consent;
        }

        @Override
        public Optional<Consent> findById(String consentId) {
            return Optional.ofNullable(data.get(consentId));
        }

        @Override
        public List<Consent> findByCustomerId(String customerId) {
            List<Consent> consents = new ArrayList<>();
            for (Consent consent : data.values()) {
                if (customerId.equals(consent.getCustomerId())) {
                    consents.add(consent);
                }
            }
            return consents;
        }

        @Override
        public List<Consent> lockDueForExpiry(Instant now, int limit) {
            return List.of(); // the sweep is ConsentExpiryServiceTest's concern
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }

        private void setInstant(Instant newCurrent) {
            this.current = newCurrent;
        }
    }
}
