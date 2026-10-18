package com.enterprise.openfinance.consentauthorization.domain.model;

import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The TPP declares VRP control parameters or a bulk file at creation; the PSU sees and
 * authorises them as declared, and nothing changes them afterwards (owner decision "PSU
 * authorises both", 2026-10-08). VRP parameters need the InitiateVRP scope, a bulk
 * declaration the InitiateBulkPayments scope, and a consent carries at most one of them.
 */
class ConsentPaymentControlsTest {

    private static final Instant NOW = Instant.parse("2026-10-18T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant EXPIRES = NOW.plus(180, ChronoUnit.DAYS);
    private static final AccountOwnershipPort ANY_HOLDER = (customerId, accountId) -> true;
    private static final String SHA256 = BulkFileDeclarationTest.SHA256;

    private static VrpControlParameters vrp(Instant from, Instant to) {
        return new VrpControlParameters(new BigDecimal("500.00"), "AED", List.of(
                new VrpPeriodicLimit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, new BigDecimal("2000.00")),
                new VrpPeriodicLimit(VrpPeriodType.DAY, VrpPeriodAlignment.CONSENT, new BigDecimal("500.00"))),
                from, to);
    }

    private static final VrpControlParameters VRP = vrp(NOW, EXPIRES);
    private static final BulkFileDeclaration BULK =
            new BulkFileDeclaration(SHA256, BulkFileType.CSV, 3, new BigDecimal("1250.50"), "AED");

    private static Consent create(Set<String> scopes, VrpControlParameters vrp, BulkFileDeclaration bulk) {
        return Consent.create(new CreateConsentCommand("CUST-1", "TPP-1", scopes, Set.of(), "Payments", EXPIRES, vrp, bulk), CLOCK);
    }

    @Test
    void aConsentWithoutEitherObjectHasNeither() {
        Consent consent = Consent.create(new CreateConsentCommand("CUST-1", "TPP-1", Set.of("InitiateVRP"), "Payments", EXPIRES), CLOCK);

        assertThat(consent.getVrpControlParameters()).isEmpty();
        assertThat(consent.getBulkFileDeclaration()).isEmpty();
    }

    @Test
    void aVrpConsentKeepsTheDeclaredControlParameters() {
        Consent consent = create(Set.of("InitiateVRP"), VRP, null);

        VrpControlParameters kept = consent.getVrpControlParameters().orElseThrow();
        assertThat(kept).isEqualTo(VRP);
        assertThat(kept.maximumIndividualAmount().toPlainString()).isEqualTo("500.00");
        assertThat(kept.periodicLimits()).extracting(l -> l.periodType().code()).containsExactly("Day", "Month");
        assertThat(consent.getBulkFileDeclaration()).isEmpty();
    }

    @Test
    void aBulkConsentKeepsTheDeclaredFile() {
        Consent consent = create(Set.of("InitiateBulkPayments"), null, BULK);

        assertThat(consent.getBulkFileDeclaration()).contains(BULK);
        assertThat(consent.getVrpControlParameters()).isEmpty();
    }

    @Test
    void vrpControlParametersNeedTheInitiateVrpScope() {
        for (Set<String> scopes : List.of(Set.of("InitiatePayments"), Set.of("InitiateBulkPayments"), Set.of("ReadAccounts"))) {
            assertThatThrownBy(() -> create(scopes, VRP, null))
                    .as(scopes.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("vrpControlParameters require the InitiateVRP scope");
        }
    }

    @Test
    void aBulkFileDeclarationNeedsTheInitiateBulkPaymentsScope() {
        for (Set<String> scopes : List.of(Set.of("InitiatePayments"), Set.of("InitiateVRP"), Set.of("ReadBalances"))) {
            assertThatThrownBy(() -> create(scopes, null, BULK))
                    .as(scopes.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("bulkFileDeclaration requires the InitiateBulkPayments scope");
        }
    }

    @Test
    void aConsentCarriesOneOfTheTwoAtMost() {
        assertThatThrownBy(() -> create(Set.of("InitiateVRP", "InitiateBulkPayments"), VRP, BULK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a consent carries either vrpControlParameters or bulkFileDeclaration, not both");
    }

    @Test
    void theVrpValidityEndsByTheConsentsExpiry() {
        assertThat(create(Set.of("InitiateVRP"), vrp(NOW, EXPIRES), null).getVrpControlParameters()).isPresent();
        assertThat(create(Set.of("InitiateVRP"), vrp(NOW.plus(1, ChronoUnit.DAYS), EXPIRES.minus(1, ChronoUnit.DAYS)), null)
                .getVrpControlParameters()).isPresent();

        assertThat(create(Set.of("InitiateVRP"), vrp(NOW.minus(5, ChronoUnit.MINUTES), EXPIRES), null).getVrpControlParameters())
                .as("a validFrom the TPP set just before creation is accepted")
                .isPresent();
        assertThatThrownBy(() -> create(Set.of("InitiateVRP"), vrp(NOW, EXPIRES.plusMillis(1)), null))
                .as("ends after the consent expires")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("vrpControlParameters validTo must not be after the consent's expiresAt");
    }

    @Test
    void authorizingAndRevokingLeaveTheDeclaredObjectsUnchanged() {
        Consent vrpConsent = create(Set.of("InitiateVRP"), VRP, null);
        Consent bulkConsent = create(Set.of("InitiateBulkPayments"), null, BULK);

        vrpConsent.authorize(Set.of("ACC-1"), ANY_HOLDER, NOW.plusSeconds(30));
        bulkConsent.authorize(Set.of("ACC-1"), ANY_HOLDER, NOW.plusSeconds(30));
        assertThat(vrpConsent.getVrpControlParameters()).contains(VRP);
        assertThat(bulkConsent.getBulkFileDeclaration()).contains(BULK);

        vrpConsent.revoke("customer request", NOW.plusSeconds(60));
        bulkConsent.expireIfDue(EXPIRES);
        assertThat(vrpConsent.getVrpControlParameters()).contains(VRP);
        assertThat(bulkConsent.getBulkFileDeclaration()).contains(BULK);
        assertThat(vrpConsent.getBulkFileDeclaration()).isEmpty();
        assertThat(bulkConsent.getVrpControlParameters()).isEmpty();
    }

    @Test
    void restoringKeepsThemAndAbsenceStaysAbsent() {
        Consent restored = Consent.restore("CONSENT-1", "CUST-1", "TPP-1", Set.of("INITIATEVRP"), Set.of(), Set.of("ACC-1"),
                false, VRP, null, "Payments", NOW, EXPIRES, ConsentStatus.AUTHORIZED, NOW.plusSeconds(30), null, null, 1L);
        Consent legacy = Consent.restore("CONSENT-2", "CUST-1", "TPP-1", Set.of("INITIATEVRP"), Set.of(), Set.of("ACC-1"),
                false, "Payments", NOW, EXPIRES, ConsentStatus.AUTHORIZED, NOW.plusSeconds(30), null, null, 1L);

        assertThat(restored.getVrpControlParameters()).contains(VRP);
        assertThat(restored.getBulkFileDeclaration()).isEmpty();
        assertThat(legacy.getVrpControlParameters()).isEmpty();
        assertThat(legacy.getBulkFileDeclaration()).isEmpty();
    }

    @Test
    void noMethodCanReplaceThemAfterCreation() {
        for (String name : new String[] {"vrpControlParameters", "bulkFileDeclaration"}) {
            Field field = Arrays.stream(Consent.class.getDeclaredFields()).filter(f -> f.getName().equals(name))
                    .findFirst().orElseThrow();
            assertThat(Modifier.isFinal(field.getModifiers())).as(name + " is final").isTrue();
        }
        for (Method method : Consent.class.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || !Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            assertThat(method.getParameterTypes())
                    .as("instance method " + method.getName() + " takes no payment controls")
                    .doesNotContain(VrpControlParameters.class, BulkFileDeclaration.class, VrpPeriodicLimit.class);
        }
        for (Class<?> type : new Class<?>[] {VrpControlParameters.class, VrpPeriodicLimit.class, BulkFileDeclaration.class}) {
            assertThat(type.isRecord()).as(type.getSimpleName() + " is an immutable record").isTrue();
        }
    }
}
