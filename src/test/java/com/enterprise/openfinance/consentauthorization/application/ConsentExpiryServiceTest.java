package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentExpiryServiceTest {

    private static final Instant CREATED = Instant.parse("2026-10-01T09:00:00Z");
    private static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");

    private final FakeStore store = new FakeStore();
    private final List<ConsentLifecycleEvent> events = new ArrayList<>();
    private final ConsentExpiryService service =
            new ConsentExpiryService(store, events::add, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void expiresEveryDueConsentOnceWithOneExpiredEventEachWithoutAnyRead() {
        Consent dueAuthorized = consent("CUST-1", CREATED.plusSeconds(3600));
        dueAuthorized.authorize(Set.of("ACC-1"), (customer, account) -> true, CREATED.plusSeconds(10));
        Consent duePending = consent("CUST-2", NOW);
        Consent notDue = consent("CUST-3", NOW.plusSeconds(1));
        store.add(dueAuthorized, duePending, notDue);

        assertThat(service.expireDueConsents(10)).isEqualTo(2);
        assertThat(service.expireDueConsents(10)).as("a second sweep finds nothing").isZero();

        assertThat(events).extracting(ConsentLifecycleEvent::eventType).containsOnly(ConsentEventType.EXPIRED);
        assertThat(events).extracting(ConsentLifecycleEvent::consentId)
                .containsExactlyInAnyOrder(dueAuthorized.getConsentId(), duePending.getConsentId());
        assertThat(store.get(dueAuthorized.getConsentId()).getStatus()).isEqualTo(ConsentStatus.EXPIRED);
        assertThat(store.get(notDue.getConsentId()).getStatus()).isEqualTo(ConsentStatus.PENDING);
        assertThat(store.reads).as("the sweep never goes through a read").isZero();
    }

    @Test
    void takesAtMostOnePageAndTheNextCallTakesTheRest() {
        store.add(consent("CUST-1", NOW.minusSeconds(30)), consent("CUST-2", NOW.minusSeconds(20)),
                consent("CUST-3", NOW.minusSeconds(10)));

        assertThat(service.expireDueConsents(2)).isEqualTo(2);
        assertThat(service.expireDueConsents(2)).isEqualTo(1);
        assertThat(events).hasSize(3);
    }

    private static Consent consent(String customer, Instant expiresAt) {
        return Consent.create(new CreateConsentCommand(customer, "TPP-1", Set.of("ReadAccounts"), Set.of(),
                "Account access", expiresAt), Clock.fixed(CREATED, ZoneOffset.UTC));
    }

    /** Stand-in for the out-port: lockDueForExpiry returns PENDING/AUTHORIZED rows due by now, oldest first. */
    private static final class FakeStore implements ConsentStore {
        private final Map<String, Consent> rows = new LinkedHashMap<>();
        int reads;

        void add(Consent... consents) {
            for (Consent consent : consents) {
                rows.put(consent.getConsentId(), consent);
            }
        }

        Consent get(String id) {
            return rows.get(id);
        }

        @Override
        public Consent save(Consent consent) {
            rows.put(consent.getConsentId(), consent);
            return consent;
        }

        @Override
        public Optional<Consent> findById(String consentId) {
            reads++;
            return Optional.ofNullable(rows.get(consentId));
        }

        @Override
        public List<Consent> findByCustomerId(String customerId) {
            reads++;
            return List.of();
        }

        @Override
        public List<Consent> lockDueForExpiry(Instant now, int limit) {
            return rows.values().stream()
                    .filter(c -> c.getStatus() == ConsentStatus.PENDING || c.getStatus() == ConsentStatus.AUTHORIZED)
                    .filter(c -> !c.getExpiresAt().isAfter(now))
                    .sorted(Comparator.comparing(Consent::getExpiresAt))
                    .limit(limit)
                    .toList();
        }
    }
}
