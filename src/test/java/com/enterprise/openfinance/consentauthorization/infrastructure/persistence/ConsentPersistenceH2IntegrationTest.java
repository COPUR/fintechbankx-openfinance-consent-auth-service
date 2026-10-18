package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeWithPkceCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.ExchangeAuthorizationCodeCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileType;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodAlignment;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodType;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodicLimit;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.in.PkceAuthorizationUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AuthorizationCodeStore;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OutboxEventJpaEntity;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.SpringDataOutboxRepository;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenSession;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out.InternalTokenSessionPort;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JPA adapters and the outbox adapter on the in-process H2 profile (schema from
 * the mappings). The same behaviour against PostgreSQL and the Flyway DDL is in
 * ConsentDurabilityPostgresIntegrationTest.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "openfinance.internal.security.jwt-hmac-secret=0123456789abcdef0123456789abcdef") // gitleaks:allow (test-only HMAC fixture)
class ConsentPersistenceH2IntegrationTest {

    @Autowired private ConsentManagementUseCase consents;
    @Autowired private PkceAuthorizationUseCase pkce;
    @Autowired private ConsentStore consentStore;
    @Autowired private AuthorizationCodeStore codeStore;
    @Autowired private InternalTokenSessionPort sessions;
    @Autowired private SpringDataOutboxRepository outbox;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void consentLifecycleIsPersistedWithAccountsVersionsAndOutboxRows() {
        Consent created = consents.createConsent(new CreateConsentCommand(
                "CUST-H2", "TPP-H2", Set.of("ReadAccounts"), Set.of("ACC-H2"), "PFM", Instant.now().plus(1, ChronoUnit.DAYS)));
        consents.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-H2")));
        consents.revokeConsent(created.getConsentId(), "customer request");

        Consent reloaded = consentStore.findById(created.getConsentId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ConsentStatus.REVOKED);
        assertThat(reloaded.getAccountIds()).containsExactly("ACC-H2");
        assertThat(reloaded.getVersion()).isEqualTo(2L);
        assertThat(consentStore.findByCustomerId("CUST-H2")).extracting(Consent::getConsentId).containsExactly(created.getConsentId());

        List<OutboxEventJpaEntity> rows = outbox.findAll().stream()
                .filter(row -> row.getAggregateId().equals(created.getConsentId()))
                .toList();
        assertThat(rows).extracting(row -> row.getTopic() + ":" + row.getEventType() + "@" + row.getAggregateVersion())
                .containsExactlyInAnyOrder("evt.of.consent.v1:OpenFinance.Consent.Created.v1@0",
                        "evt.of.consent.v1:OpenFinance.Consent.Authorized.v1@1",
                        "evt.of.consent.v1:OpenFinance.Consent.Revoked.v1@2");
        assertThat(rows).allSatisfy(row -> assertThat(row.getPayload()).contains("\"producer\":\"svc-of-consent-authorization\""));
        assertThat(outbox.countByPublishedAtIsNull()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void theFullBalancesGrantSurvivesAReload() {
        Consent created = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-FB", "TPP-H2", Set.of("ReadBalances"), "Treasury", Instant.now().plus(1, ChronoUnit.DAYS)));
        assertThat(consentStore.findById(created.getConsentId()).orElseThrow().isFullBalancesGranted()).isFalse();

        consents.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-H2"), true));

        Consent reloaded = consentStore.findById(created.getConsentId()).orElseThrow();
        assertThat(reloaded.isFullBalancesGranted()).isTrue();
        assertThat(reloaded.getVersion()).isEqualTo(1L);
    }

    @Test
    void theDeclaredPaymentControlsSurviveReloadsAuthorizationAndRevocation() {
        Instant expires = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
        VrpControlParameters vrp = new VrpControlParameters(new BigDecimal("1.250"), "KWD", List.of(
                new VrpPeriodicLimit(VrpPeriodType.YEAR, VrpPeriodAlignment.CALENDAR, new BigDecimal("900")),
                new VrpPeriodicLimit(VrpPeriodType.WEEK, VrpPeriodAlignment.CONSENT, new BigDecimal("25.5"))),
                expires.minus(20, ChronoUnit.DAYS), expires.minus(1, ChronoUnit.DAYS));
        BulkFileDeclaration bulk = new BulkFileDeclaration(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", BulkFileType.JSON, 12,
                new BigDecimal("1000000.01"), "AED");
        Consent withVrp = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-PC", "TPP-H2", Set.of("InitiateVRP"), Set.of(), "Sweeping", expires, vrp, null));
        Consent withBulk = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-PC", "TPP-H2", Set.of("InitiateBulkPayments"), Set.of(), "Payroll", expires, null, bulk));
        Consent without = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-PC", "TPP-H2", Set.of("InitiatePayments"), "Payments", expires));

        assertThat(consentStore.findById(withVrp.getConsentId()).orElseThrow().getVrpControlParameters()).contains(vrp);
        consents.authorizeConsent(new AuthorizeConsentCommand(withVrp.getConsentId(), Set.of("ACC-H2")));
        consents.authorizeConsent(new AuthorizeConsentCommand(withBulk.getConsentId(), Set.of("ACC-H2")));
        consents.revokeConsent(withVrp.getConsentId(), "customer request");

        Consent vrpReloaded = consentStore.findById(withVrp.getConsentId()).orElseThrow();
        assertThat(vrpReloaded.getStatus()).isEqualTo(ConsentStatus.REVOKED);
        assertThat(vrpReloaded.getVrpControlParameters()).contains(vrp);
        assertThat(vrpReloaded.getVrpControlParameters().orElseThrow().maximumIndividualAmount().toPlainString()).isEqualTo("1.250");
        assertThat(vrpReloaded.getBulkFileDeclaration()).isEmpty();
        Consent bulkReloaded = consentStore.findById(withBulk.getConsentId()).orElseThrow();
        assertThat(bulkReloaded.getBulkFileDeclaration()).contains(bulk);
        assertThat(bulkReloaded.getVrpControlParameters()).isEmpty();
        Consent withoutReloaded = consentStore.findById(without.getConsentId()).orElseThrow();
        assertThat(withoutReloaded.getVrpControlParameters()).isEmpty();
        assertThat(withoutReloaded.getBulkFileDeclaration()).isEmpty();

        List<String> vrpPayloads = outbox.findAll().stream()
                .filter(row -> row.getAggregateId().equals(withVrp.getConsentId()))
                .map(OutboxEventJpaEntity::getPayload)
                .toList();
        assertThat(vrpPayloads).hasSize(3).allSatisfy(payload -> assertThat(payload)
                .contains("\"maximumIndividualAmount\":\"1.250\"")
                .contains("{\"periodType\":\"Week\",\"periodAlignment\":\"Consent\",\"amount\":\"25.500\"}")
                .doesNotContain("bulkFileDeclaration"));
    }

    @Test
    void staleCopiesAreRejected() {
        Consent created = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-STALE", "TPP-H2", Set.of("ReadAccounts"), "PFM", Instant.now().plus(1, ChronoUnit.DAYS)));
        Consent stale = consentStore.findById(created.getConsentId()).orElseThrow();
        consents.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-1")));

        stale.revoke("late", Instant.now());
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> consentStore.save(stale)))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class)
                .satisfies(e -> assertThat(stackTrace(e)).as("no consent id in exception messages")
                        .doesNotContain(created.getConsentId()));
    }

    private static String stackTrace(Throwable e) {
        java.io.StringWriter out = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(out));
        return out.toString();
    }

    @Test
    void authorizationCodesAreSingleUseAndTokenSessionsCanBeRevoked() throws Exception {
        Consent consent = consents.createConsent(new CreateConsentCommand(
                "CUST-H2-PKCE", "TPP-H2-PKCE", Set.of("ReadAccounts"), "PFM", Instant.now().plus(1, ChronoUnit.DAYS)));
        consents.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1")));
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String code = pkce.authorize(new AuthorizeWithPkceCommand("code", "TPP-H2-PKCE", "https://tpp/cb",
                "ReadAccounts", "s", consent.getConsentId(), challenge, "S256")).code();

        pkce.exchange(new ExchangeAuthorizationCodeCommand("authorization_code", code, verifier, "TPP-H2-PKCE", "https://tpp/cb"));
        assertThat(codeStore.findByCode(code).orElseThrow().isConsumed()).isTrue();

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> sessions.save(InternalTokenSession.active("jti-h2", "svc", now, now.plusSeconds(900))));
        tx.executeWithoutResult(status -> sessions.save(InternalTokenSession.active("jti-h2", "svc", now, now.plusSeconds(900))));
        assertThat(sessions.isActive("jti-h2", now.plusSeconds(1))).isTrue();
        tx.executeWithoutResult(status -> sessions.deactivateAllForSubject("svc", now.plusSeconds(2)));
        assertThat(sessions.isActive("jti-h2", now.plusSeconds(3))).isFalse();
        tx.executeWithoutResult(status -> sessions.deactivate("jti-h2", now.plusSeconds(4)));
    }
}
