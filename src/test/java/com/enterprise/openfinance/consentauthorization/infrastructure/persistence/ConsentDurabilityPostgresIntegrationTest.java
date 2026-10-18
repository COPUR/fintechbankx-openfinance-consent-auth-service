package com.enterprise.openfinance.consentauthorization.infrastructure.persistence;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.PostgresTestDatabase;
import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeWithPkceCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.ExchangeAuthorizationCodeCommand;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentEventType;
import com.enterprise.openfinance.consentauthorization.domain.event.ConsentLifecycleEvent;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileDeclaration;
import com.enterprise.openfinance.consentauthorization.domain.model.BulkFileType;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpControlParameters;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodAlignment;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodType;
import com.enterprise.openfinance.consentauthorization.domain.model.VrpPeriodicLimit;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.in.PkceAuthorizationUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentEventPort;
import com.enterprise.openfinance.consentauthorization.domain.port.out.ConsentStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OperatorParkCounter;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.OutboxRelay;
import com.enterprise.openfinance.consentauthorization.infrastructure.outbox.SpringDataOutboxRepository;
import com.enterprise.openfinance.consentauthorization.domain.exception.OAuthProtocolException;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopReplayStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenSession;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.port.out.InternalTokenSessionPort;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.bearer;
import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.dpop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The whole service on PostgreSQL: Flyway builds sc_of_consent_authorization,
 * Hibernate validates every mapping, consent changes and their outbox rows commit
 * atomically, the relay's native queries run, and a PKCE code is single-use under
 * concurrency. Skipped without TEST_DB_URL.
 */
@Tag("integration")
@SpringBootTest(properties = {
        "openfinance.outbox.relay.enabled=false",
        // The tests drive the expiry sweep themselves (ConsentExpiryUseCase).
        "openfinance.consent.expiry-sweep.enabled=false",
        // ...and the operator-park count (OperatorParkCounter).
        "openfinance.outbox.park-count.enabled=false",
        "openfinance.security.dpop.replay-store=database",
        "openfinance.security.dpop.public-base-url=http://localhost",
        "openfinance.internal.security.jwt-hmac-secret=0123456789abcdef0123456789abcdef" // gitleaks:allow (test-only HMAC fixture)
})
@AutoConfigureMockMvc
@Import(DpopTestSupport.TestTokens.class)
class ConsentDurabilityPostgresIntegrationTest {

    private static final String SCHEMA = "sc_of_consent_authorization.";

    @BeforeAll
    static void requireDatabase() {
        PostgresTestDatabase.assumeAvailable();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
    }

    @Autowired private ConsentManagementUseCase consentManagement;
    @Autowired private PkceAuthorizationUseCase pkceAuthorization;
    @Autowired private ConsentStore consentStore;
    @Autowired private com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentExpiryUseCase consentExpiry;
    @Autowired private ConsentEventPort consentEventPort;
    @Autowired private InternalTokenSessionPort tokenSessionPort;
    @Autowired private SpringDataOutboxRepository outbox;
    @Autowired private DpopReplayStore dpopReplayStore;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;

    private TransactionTemplate transactions;

    @BeforeEach
    void cleanDatabase() {
        transactions = new TransactionTemplate(transactionManager);
        jdbc.execute("TRUNCATE TABLE " + SCHEMA + "outbox_event, " + SCHEMA + "authorization_code_grants, "
                + SCHEMA + "consent_scopes, " + SCHEMA + "consent_accounts, "
                + SCHEMA + "internal_token_sessions, " + SCHEMA + "internal_system_secrets, "
                + SCHEMA + "dpop_proof_jti CASCADE");
        // consents cannot be truncated (V11); deleting them cascades to their child rows.
        jdbc.execute("DELETE FROM " + SCHEMA + "consents");
    }

    @Test
    void commitsConsentAndOutboxAtomicallyAndRollsBothBackOnFailure() {
        Consent committed = consentManagement.createConsent(command("CUST-ATOMIC", Set.of("ACC-1", "ACC-2")));

        assertThat(count("consents")).isOne();
        assertThat(count("consent_accounts")).as("nothing bound before the PSU selects").isZero();
        assertThat(count("consent_requested_accounts")).isEqualTo(2);
        Map<String, Object> row = jdbc.queryForMap(
                "select topic, aggregate_version, payload->>'eventType' as event_type, payload->'data'->'accountIds' as accounts "
                        + "from " + SCHEMA + "outbox_event where aggregate_id = ?", committed.getConsentId());
        assertThat(row.get("topic")).isEqualTo("evt.of.consent.v1");
        assertThat(row.get("event_type")).isEqualTo("OpenFinance.Consent.Created.v1");
        assertThat(((Number) row.get("aggregate_version")).longValue()).isZero();
        assertThat(String.valueOf(row.get("accounts"))).as("the TPP's request is never published").isEqualTo("[]");

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            Consent rolledBack = consentStore.save(Consent.create(command("CUST-ROLLBACK", Set.of()), Clock.systemUTC()));
            consentEventPort.publish(ConsentLifecycleEvent.from(rolledBack, ConsentEventType.CREATED, rolledBack.getCreatedAt()));
            throw new IllegalStateException("force transaction rollback");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count("consents")).isOne();
        assertThat(count("outbox_event")).isOne();
    }

    @Test
    void aggregateVersionFollowsTheRowVersionAcrossTheLifecycleOverHttp() throws Exception {
        String body = mvc.perform(post("/open-finance/v1/consents").with(dpop("tpp.TPP-PG"))
                        .header("X-FAPI-Interaction-ID", "corr-pg-1")
                        .contentType("application/json")
                        .content("""
                                {"customerId":"CUST-PG","participantId":"TPP-PG","scopes":["ReadAccounts"],
                                 "purpose":"PFM","expiresAt":"%s"}""".formatted(Instant.now().plus(1, ChronoUnit.DAYS))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String consentId = body.replaceAll(".*\"consentId\":\"([^\"]+)\".*", "$1");

        mvc.perform(post("/api/v1/consents/{id}/authorize", consentId).with(bearer("psu.CUST-PG"))
                        .contentType("application/json").content("{\"accountIds\":[\"ACC-PG-1\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/consents/{id}/authorize", consentId).with(bearer("psu.CUST-PG"))
                        .contentType("application/json").content("{\"accountIds\":[\"ACC-PG-1\"]}"))
                .andExpect(status().isOk());
        mvc.perform(patch("/open-finance/v1/consents/{id}/revoke", consentId).with(dpop("tpp.TPP-PG"))
                        .contentType("application/json").content("{\"reason\":\"customer request\"}"))
                .andExpect(status().isOk());

        List<String> versions = jdbc.queryForList(
                "select topic || ':' || event_type || '@' || aggregate_version from " + SCHEMA + "outbox_event where aggregate_id = ? order by created_seq",
                String.class, consentId);
        assertThat(versions).containsExactly(
                "evt.of.consent.v1:OpenFinance.Consent.Created.v1@0", "evt.of.consent.v1:OpenFinance.Consent.Authorized.v1@1",
                "evt.of.consent.v1:OpenFinance.Consent.Revoked.v1@2");
        assertThat(jdbc.queryForObject("select version from " + SCHEMA + "consents where consent_id = ?", Long.class, consentId))
                .isEqualTo(2L);
        assertThat(jdbc.queryForObject("select correlation_id from " + SCHEMA + "outbox_event where event_type = 'OpenFinance.Consent.Created.v1'",
                String.class)).isEqualTo("corr-pg-1");
        assertThat(jdbc.queryForObject("select count(*) from " + SCHEMA + "outbox_event where payload::text like '%customer request%'",
                Long.class)).isZero();
        assertThat(count("dpop_proof_jti")).isEqualTo(2);
    }

    @Test
    void persistsTheFullBalancesGrantAndPublishesItOnEveryLaterFact() {
        Consent granted = consentManagement.createConsent(new CreateConsentCommand(
                "CUST-PG-FB", "TPP-PG", Set.of("ReadAccounts", "ReadBalances"), "Treasury", Instant.now().plus(1, ChronoUnit.DAYS)));
        Consent masked = consentManagement.createConsent(new CreateConsentCommand(
                "CUST-PG-FB", "TPP-PG", Set.of("ReadBalances"), "Treasury", Instant.now().plus(1, ChronoUnit.DAYS)));
        assertThat(fullBalancesColumn(granted.getConsentId())).as("created: masked").isFalse();

        consentManagement.authorizeConsent(new AuthorizeConsentCommand(granted.getConsentId(), Set.of("ACC-FB-1"), true));
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(masked.getConsentId(), Set.of("ACC-FB-1")));
        consentManagement.revokeConsent(granted.getConsentId(), "customer request");

        assertThat(fullBalancesColumn(granted.getConsentId())).isTrue();
        assertThat(fullBalancesColumn(masked.getConsentId())).isFalse();
        assertThat(consentStore.findById(granted.getConsentId()).orElseThrow().isFullBalancesGranted()).isTrue();
        assertThat(consentStore.findById(masked.getConsentId()).orElseThrow().isFullBalancesGranted()).isFalse();
        assertThat(jdbc.queryForList("select event_type || '=' || (payload->'data'->>'fullBalancesGranted') from " + SCHEMA
                + "outbox_event where aggregate_id = ? order by created_seq", String.class, granted.getConsentId()))
                .containsExactly("OpenFinance.Consent.Created.v1=false", "OpenFinance.Consent.Authorized.v1=true",
                        "OpenFinance.Consent.Revoked.v1=true");
    }

    @Test
    void fullBalancesGrantedIsANotNullBooleanColumnThatDefaultsToMasked() {
        assertThat(jdbc.queryForMap("select data_type, is_nullable, column_default from information_schema.columns "
                + "where table_schema = 'sc_of_consent_authorization' and table_name = 'consents' "
                + "and column_name = 'full_balances_granted'"))
                .containsEntry("data_type", "boolean").containsEntry("is_nullable", "NO").containsEntry("column_default", "false");
        jdbc.update("insert into " + SCHEMA + "consents (consent_id, customer_id, participant_id, purpose, status, created_at, expires_at) "
                + "values ('CONSENT-SQL', 'CUST-SQL', 'TPP-SQL', 'PFM', 'PENDING', now(), now() + interval '1 day')");

        assertThat(fullBalancesColumn("CONSENT-SQL")).isFalse();
        assertThat(consentStore.findById("CONSENT-SQL").orElseThrow().isFullBalancesGranted()).isFalse();
    }

    private Boolean fullBalancesColumn(String consentId) {
        return jdbc.queryForObject("select full_balances_granted from " + SCHEMA + "consents where consent_id = ?",
                Boolean.class, consentId);
    }

    @Test
    void persistsTheDeclaredPaymentControlsInTypedColumnsAndPublishesThemOnEveryFact() {
        Instant expires = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MICROS);
        VrpControlParameters vrp = new VrpControlParameters(new java.math.BigDecimal("500"), "AED", List.of(
                new VrpPeriodicLimit(VrpPeriodType.MONTH, VrpPeriodAlignment.CALENDAR, new java.math.BigDecimal("2000")),
                new VrpPeriodicLimit(VrpPeriodType.DAY, VrpPeriodAlignment.CONSENT, new java.math.BigDecimal("500"))),
                expires.minus(20, ChronoUnit.DAYS), expires);
        BulkFileDeclaration bulk = new BulkFileDeclaration(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", BulkFileType.CSV, 3,
                new java.math.BigDecimal("1250.5"), "AED");
        Consent withVrp = consentManagement.createConsent(new CreateConsentCommand(
                "CUST-PG-PC", "TPP-PG", Set.of("InitiateVRP"), Set.of(), "Sweeping", expires, vrp, null));
        Consent withBulk = consentManagement.createConsent(new CreateConsentCommand(
                "CUST-PG-PC", "TPP-PG", Set.of("InitiateBulkPayments"), Set.of(), "Payroll", expires, null, bulk));
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(withVrp.getConsentId(), Set.of("ACC-PC-1")));
        consentManagement.revokeConsent(withVrp.getConsentId(), "customer request");

        assertThat(jdbc.queryForMap("select vrp_maximum_individual_amount::text as max, vrp_currency, bulk_file_hash "
                + "from " + SCHEMA + "consents where consent_id = ?", withVrp.getConsentId()))
                .containsEntry("max", "500.0000").containsEntry("vrp_currency", "AED").containsEntry("bulk_file_hash", null);
        assertThat(jdbc.queryForList("select period_type || '/' || period_alignment || '=' || amount::text from " + SCHEMA
                + "consent_vrp_periodic_limits where consent_id = ? order by period_type", String.class, withVrp.getConsentId()))
                .containsExactly("DAY/CONSENT=500.0000", "MONTH/CALENDAR=2000.0000");
        assertThat(jdbc.queryForMap("select bulk_file_type, bulk_transaction_count, bulk_control_sum::text as sum, "
                + "vrp_currency from " + SCHEMA + "consents where consent_id = ?", withBulk.getConsentId()))
                .containsEntry("bulk_file_type", "CSV").containsEntry("bulk_transaction_count", 3)
                .containsEntry("sum", "1250.5000").containsEntry("vrp_currency", null);

        assertThat(consentStore.findById(withVrp.getConsentId()).orElseThrow().getVrpControlParameters()).contains(vrp);
        assertThat(consentStore.findById(withBulk.getConsentId()).orElseThrow().getBulkFileDeclaration()).contains(bulk);
        assertThat(jdbc.queryForList("select event_type || '=' || (payload->'data'->'vrpControlParameters'->>'maximumIndividualAmount')"
                + " || ':' || (payload->'data'->'bulkFileDeclaration' is not null) from " + SCHEMA
                + "outbox_event where aggregate_id = ? order by created_seq", String.class, withVrp.getConsentId()))
                .containsExactly("OpenFinance.Consent.Created.v1=500.00:false", "OpenFinance.Consent.Authorized.v1=500.00:false",
                        "OpenFinance.Consent.Revoked.v1=500.00:false");
    }

    @Test
    void theDatabaseRefusesPartialOrCombinedPaymentControls() {
        String insert = "insert into " + SCHEMA + "consents (consent_id, customer_id, participant_id, purpose, status, "
                + "created_at, expires_at, %s) values ('%s', 'CUST-SQL', 'TPP-SQL', 'PFM', 'PENDING', now(), "
                + "now() + interval '1 day', %s)";
        String vrpColumns = "vrp_maximum_individual_amount, vrp_currency, vrp_valid_from, vrp_valid_to";
        String vrpValues = "500, 'AED', now(), now() + interval '1 hour'";
        String bulkColumns = "bulk_file_hash, bulk_file_type, bulk_transaction_count, bulk_control_sum, bulk_currency";
        String bulkValues = "'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855', 'CSV', 3, 10, 'AED'";

        // A VRP consent and its limits are written in one transaction, as the service does (V11).
        transactions.executeWithoutResult(status -> {
            jdbc.update(insert.formatted(vrpColumns, "CONSENT-SQL-VRP", vrpValues));
            jdbc.update("insert into " + SCHEMA + "consent_vrp_periodic_limits (consent_id, period_type, period_alignment, amount) "
                    + "values ('CONSENT-SQL-VRP', 'MONTH', 'CALENDAR', 2000)");
        });
        jdbc.update(insert.formatted(bulkColumns, "CONSENT-SQL-BULK", bulkValues));
        for (String[] invalid : new String[][] {
                {"vrp_maximum_individual_amount, vrp_currency", "500, 'AED'"},
                {"bulk_file_hash, bulk_file_type", "'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855', 'CSV'"},
                {vrpColumns + ", " + bulkColumns, vrpValues + ", " + bulkValues},
                {vrpColumns, "0, 'AED', now(), now() + interval '1 hour'"},
                {vrpColumns, "500, 'AED', now(), now() - interval '1 hour'"},
                {bulkColumns, bulkValues.replace("'CSV', 3", "'CSV', 0")},
                {bulkColumns, bulkValues.replace("'e3b0", "'E3B0")},
                {bulkColumns, bulkValues.replace("'CSV'", "'XML'")}}) {
            assertThatThrownBy(() -> jdbc.update(insert.formatted(invalid[0], "CONSENT-SQL-BAD", invalid[1])))
                    .as(invalid[0] + " = " + invalid[1])
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            jdbc.update(insert.formatted(vrpColumns, "CONSENT-SQL-VRP2", vrpValues));
            for (String alignment : new String[] {"CALENDAR", "CONSENT"}) {
                jdbc.update("insert into " + SCHEMA + "consent_vrp_periodic_limits (consent_id, period_type, "
                        + "period_alignment, amount) values ('CONSENT-SQL-VRP2', 'MONTH', '" + alignment + "', 3000)");
            }
        }))
                .as("one limit per period type")
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update("insert into " + SCHEMA + "consent_vrp_periodic_limits "
                + "(consent_id, period_type, period_alignment, amount) values ('CONSENT-SQL-VRP', 'YEAR', 'CALENDAR', 9000)"))
                .as("a limit added to an existing consent")
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasMessageContaining("fixed from creation");

        assertThat(consentStore.findById("CONSENT-SQL-VRP").orElseThrow().getVrpControlParameters().orElseThrow()
                .periodicLimits()).extracting(limit -> limit.periodType().code()).containsExactly("Month");
        assertThat(consentStore.findById("CONSENT-SQL-BULK").orElseThrow().getBulkFileDeclaration().orElseThrow()
                .controlSum().toPlainString()).isEqualTo("10.00");
    }

    @Test
    void rejectsAWriteFromAStaleCopyOfTheConsent() {
        Consent created = consentManagement.createConsent(command("CUST-STALE", Set.of()));
        Consent staleCopy = consentStore.findById(created.getConsentId()).orElseThrow();
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-1")));

        staleCopy.revoke("late writer", Instant.now());
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> consentStore.save(staleCopy)))
                .isInstanceOf(OptimisticLockingFailureException.class)
                .hasMessageNotContaining(created.getConsentId());
        assertThat(consentStore.findById(created.getConsentId()).orElseThrow().getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
    }

    @Test
    void relayPublishesCommittedRowsInOrderUsingTheAdvisoryLock() {
        consentManagement.createConsent(command("CUST-RELAY-1", Set.of()));
        consentManagement.createConsent(command("CUST-RELAY-2", Set.of()));
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));
        OutboxRelay relay = new OutboxRelay(outbox, kafka, transactions, Clock.systemUTC(), 10,
                Duration.ofSeconds(1), Duration.ofDays(7));

        assertThat(relay.relayOnce()).isEqualTo(2);
        assertThat(relay.relayOnce()).isZero();
        assertThat(outbox.countByPublishedAtIsNull()).isZero();
        assertThat(relay.purgePublished()).isZero();
    }

    @Test
    void reloadsConsentAndTokenSessionFromPostgres() {
        Consent created = consentManagement.createConsent(command("CUST-DURABLE", Set.of()));
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(created.getConsentId(), Set.of("ACC-1")));

        Consent reloaded = consentStore.findById(created.getConsentId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ConsentStatus.AUTHORIZED);
        assertThat(reloaded.getScopes()).containsExactlyInAnyOrder("READACCOUNTS", "READBALANCES");
        assertThat(count("outbox_event")).isEqualTo(2);

        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        InternalTokenSession session = InternalTokenSession.active(
                "jti-durable", "service-account", issuedAt, issuedAt.plus(15, ChronoUnit.MINUTES));
        transactions.executeWithoutResult(status -> tokenSessionPort.save(session));

        assertThat(tokenSessionPort.isActive("jti-durable", issuedAt.plusSeconds(1))).isTrue();
        transactions.executeWithoutResult(status -> tokenSessionPort.deactivate("jti-durable", issuedAt.plusSeconds(2)));
        assertThat(tokenSessionPort.isActive("jti-durable", issuedAt.plusSeconds(3))).isFalse();
        transactions.executeWithoutResult(status -> tokenSessionPort.deactivateAllForSubject("service-account", issuedAt));
    }

    @Test
    void dpopReplayStoreIsSharedThroughTheDatabase() {
        Instant expiry = Instant.now().plusSeconds(60);
        assertThat(dpopReplayStore.markUsed("hash-1", expiry)).isTrue();
        assertThat(dpopReplayStore.markUsed("hash-1", expiry)).isFalse();
        dpopReplayStore.markUsed("hash-old", Instant.now().minusSeconds(1));
        assertThat(dpopReplayStore.purgeExpired(Instant.now())).isEqualTo(1);
    }

    @Test
    void allowsExactlyOneConcurrentAuthorizationCodeExchange() throws Exception {
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        Consent consent = consentManagement.createConsent(command("CUST-CONCURRENT", Set.of()));
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(consent.getConsentId(), Set.of("ACC-1")));
        String code = pkceAuthorization.authorize(new AuthorizeWithPkceCommand(
                "code", "TPP-REGULATED", "https://tpp.example/callback", "ReadAccounts ReadBalances",
                "state-1", consent.getConsentId(), challenge(verifier), "S256")).code();

        ExchangeAuthorizationCodeCommand exchange = new ExchangeAuthorizationCodeCommand(
                "authorization_code", code, verifier, "TPP-REGULATED", "https://tpp.example/callback");
        CyclicBarrier startTogether = new CyclicBarrier(2);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> first = executor.submit(() -> exchange(startTogether, exchange));
            Future<Boolean> second = executor.submit(() -> exchange(startTogether, exchange));

            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
        }

        assertThat(jdbc.queryForObject("select consumed from " + SCHEMA + "authorization_code_grants where code = ?",
                Boolean.class, code)).isTrue();
    }

    private boolean exchange(CyclicBarrier barrier, ExchangeAuthorizationCodeCommand command) throws Exception {
        barrier.await();
        try {
            pkceAuthorization.exchange(command);
            return true;
        } catch (OAuthProtocolException exception) {
            assertThat(exception.getMessage()).contains("already been consumed");
            return false;
        }
    }

    @Test
    void relayableBatchHoldsBackOnlyLaterEventsOfAConsentWithAParkedEvent() {
        Instant now = Instant.now();
        insertOutbox("PARKED-1", "CONSENT-P", "PARKED", now);
        insertOutbox("LATER-OF-PARKED", "CONSENT-P", "PENDING", null);
        insertOutbox("FREE-1", "CONSENT-F", "PENDING", null);
        insertOutbox("FREE-2", "CONSENT-F", "PENDING", null);
        insertOutbox("OTHER-1", "CONSENT-O", "PENDING", null);

        List<String> relayable = transactions.execute(status -> outbox.findRelayableBatch(50).stream()
                .map(row -> row.getCorrelationId()).toList());

        assertThat(relayable).containsExactly("FREE-1", "FREE-2", "OTHER-1");
        assertThat(outbox.countByStatus("PARKED")).isOne();
        assertThat(outbox.countByStatus("PENDING")).isEqualTo(4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyParkIsCountedOnceRelayParksAtOnceAndOperatorParksOnTheNextRun() {
        consentManagement.createConsent(command("CUST-PARK-1", Set.of()));
        consentManagement.createConsent(command("CUST-PARK-2", Set.of()));
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new org.apache.kafka.common.errors.RecordTooLargeException("big")))
                .thenReturn(CompletableFuture.completedFuture((SendResult<String, String>) null));
        io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        OutboxRelay relay = new OutboxRelay(outbox, kafka, transactions, Clock.systemUTC(), 10,
                Duration.ofSeconds(1), Duration.ofDays(7), OutboxRelay.RetryPolicy.DEFAULT, meters);

        assertThat(relay.relayOnce()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select park_counted from " + SCHEMA + "outbox_event where status = 'PARKED'",
                Boolean.class)).as("counted when the relay parked it").isTrue();
        assertThat(meters.get("outbox.parked.events").tag("exception", "RecordTooLargeException").counter().count()).isOne();

        // Operator park and replay as scripts/ops/outbox-park.sh does them, outside the app.
        insertOutbox("OPERATOR-1", "CONSENT-OP", "PENDING", null);
        jdbc.update("update " + SCHEMA + "outbox_event set status = 'PARKED', parked_at = now(), park_counted = false, "
                + "parked_reason = 'park by ops: INC-1' where correlation_id = 'OPERATOR-1'");
        relay.relayOnce();
        relay.relayOnce();
        assertThat(meters.get("outbox.parked.events").tag("exception", "OperatorPark").counter().count())
                .as("the operator park is counted once, not on every run").isOne();
        assertThat(jdbc.queryForObject("select park_counted from " + SCHEMA + "outbox_event where correlation_id = 'OPERATOR-1'",
                Boolean.class)).isTrue();

        jdbc.update("update " + SCHEMA + "outbox_event set status = 'PENDING', parked_at = null, parked_reason = null, "
                + "park_counted = false where correlation_id = 'OPERATOR-1'");
        jdbc.update("update " + SCHEMA + "outbox_event set status = 'PARKED', parked_at = now(), "
                + "parked_reason = 'park by ops: INC-2' where correlation_id = 'OPERATOR-1'");
        relay.relayOnce();
        assertThat(meters.get("outbox.parked.events").tag("exception", "OperatorPark").counter().count())
                .as("a park after a replay is counted again").isEqualTo(2.0);
    }

    @Test
    void operatorParksAreCountedWithTheRelayOffOncePerRowAndOnlyUnderTheRelayLock() throws Exception {
        io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        OperatorParkCounter counter = new OperatorParkCounter(outbox, transactions, meters);
        insertOutbox("OPERATOR-OFF", "CONSENT-OP-OFF", "PENDING", null);
        jdbc.update("update " + SCHEMA + "outbox_event set status = 'PARKED', parked_at = now(), park_counted = false, "
                + "parked_reason = 'park by ops: INC-3' where correlation_id = 'OPERATOR-OFF'");

        java.util.concurrent.CountDownLatch lockHeld = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> relayReplica = executor.submit(() -> transactions.executeWithoutResult(status -> {
                assertThat(outbox.tryRelayLock(OutboxRelay.RELAY_LOCK_KEY)).isTrue();
                lockHeld.countDown();
                try {
                    release.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(lockHeld.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(counter.countUnderRelayLock()).as("another replica holds the relay lock").isZero();
            release.countDown();
            relayReplica.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }

        assertThat(counter.countUnderRelayLock()).isOne();
        assertThat(counter.countUnderRelayLock()).as("counted once").isZero();
        assertThat(meters.get("outbox.parked.events").tag("exception", "OperatorPark").counter().count()).isOne();
        assertThat(jdbc.queryForObject("select park_counted from " + SCHEMA + "outbox_event "
                + "where correlation_id = 'OPERATOR-OFF'", Boolean.class)).isTrue();
    }

    @Test
    void theExpirySweepEmitsExactlyOneExpiredEventWithoutAnyRead() {
        Consent authorized = consentManagement.createConsent(command("CUST-SWEEP-1", Set.of()));
        consentManagement.authorizeConsent(new AuthorizeConsentCommand(authorized.getConsentId(), Set.of("ACC-1")));
        Consent pending = consentManagement.createConsent(command("CUST-SWEEP-2", Set.of()));
        Consent stillValid = consentManagement.createConsent(command("CUST-SWEEP-3", Set.of()));
        backdateExpiry(authorized.getConsentId());
        backdateExpiry(pending.getConsentId());

        assertThat(consentExpiry.expireDueConsents(50)).isEqualTo(2);
        assertThat(consentExpiry.expireDueConsents(50)).as("a second sweep finds nothing").isZero();

        assertThat(jdbc.queryForList("select consent_id || ':' || status from " + SCHEMA + "consents order by consent_id",
                String.class)).containsExactlyInAnyOrder(authorized.getConsentId() + ":EXPIRED",
                pending.getConsentId() + ":EXPIRED", stillValid.getConsentId() + ":PENDING");
        assertThat(jdbc.queryForList("select aggregate_id from " + SCHEMA + "outbox_event where event_type = "
                + "'OpenFinance.Consent.Expired.v1'", String.class))
                .containsExactlyInAnyOrder(authorized.getConsentId(), pending.getConsentId());
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aConsentLockedByAnotherReplicaIsSkippedNotWaitedFor() throws Exception {
        Consent locked = consentManagement.createConsent(command("CUST-SWEEP-LOCK", Set.of()));
        Consent free = consentManagement.createConsent(command("CUST-SWEEP-FREE", Set.of()));
        backdateExpiry(locked.getConsentId());
        backdateExpiry(free.getConsentId());
        java.util.concurrent.CountDownLatch rowLocked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> otherReplica = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForList("select consent_id from " + SCHEMA + "consents where consent_id = ? for update",
                        locked.getConsentId());
                rowLocked.countDown();
                try {
                    // Bounded: if the sweep waited for this row instead of skipping it, the
                    // test fails on lock_timeout or @Timeout rather than hanging.
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            try {
                assertThat(rowLocked.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(consentExpiry.expireDueConsents(50)).as("only the row nobody holds").isEqualTo(1);
            } finally {
                release.countDown();
            }
            otherReplica.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }

        assertThat(consentExpiry.expireDueConsents(50)).as("the skipped row on the next sweep").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from " + SCHEMA + "outbox_event where event_type = "
                + "'OpenFinance.Consent.Expired.v1'", Long.class)).isEqualTo(2);
    }

    @Test
    void theSweepTransactionWaitsAtMostTwoSecondsForARowLock() {
        String lockTimeout = transactions.execute(status -> {
            consentStore.lockDueForExpiry(Instant.now(), 1);
            return jdbc.queryForObject("select current_setting('lock_timeout')", String.class);
        });
        assertThat(lockTimeout).as("SET LOCAL lock_timeout in the sweep transaction").isEqualTo("2s");
        assertThat(jdbc.queryForObject("select current_setting('lock_timeout')", String.class))
                .as("local to that transaction").isEqualTo("0");
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aReadThatRacesTheSweepReturnsTheExpiredConsentInsteadOfAConflict() throws Exception {
        Consent due = consentManagement.createConsent(command("CUST-READ-RACE", Set.of()));
        backdateExpiry(due.getConsentId());
        java.util.concurrent.CountDownLatch swept = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // Another replica's sweep: the consent is EXPIRED in its transaction, which still holds the row.
            Future<Integer> sweep = executor.submit(() -> transactions.execute(status -> {
                int expired = consentExpiry.expireDueConsents(50);
                swept.countDown();
                try {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return expired;
            }));
            Future<java.util.Optional<Consent>> read;
            try {
                assertThat(swept.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                // The TPP's read sees the committed (still PENDING, past expiry) row and tries to expire it too.
                read = executor.submit(() -> consentManagement.getConsent(due.getConsentId()));
                awaitABackendWaitingForALock();
            } finally {
                release.countDown();
            }
            assertThat(sweep.get(20, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(read.get(20, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the read answers with the sweep's result, not 409")
                    .hasValueSatisfying(consent -> assertThat(consent.getStatus()).isEqualTo(ConsentStatus.EXPIRED));
        }

        assertThat(jdbc.queryForObject("select count(*) from " + SCHEMA + "outbox_event where aggregate_id = ? "
                + "and payload->>'eventType' = 'OpenFinance.Consent.Expired.v1'", Long.class, due.getConsentId()))
                .as("one EXPIRED event, the sweep's").isOne();
    }

    private void awaitABackendWaitingForALock() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.queryForObject("select count(*) from pg_stat_activity "
                    + "where datname = current_database() and wait_event_type = 'Lock'", Long.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no backend waited for the sweep's row lock");
    }

    private void backdateExpiry(String consentId) {
        jdbc.update("update " + SCHEMA + "consents set created_at = now() - interval '2 hours', "
                + "expires_at = now() - interval '1 minute' where consent_id = ?", consentId);
    }

    @Test
    void aParkedRowNeedsAReason() {
        assertThatThrownBy(() -> jdbc.update("insert into " + SCHEMA + "outbox_event (event_id, aggregate_type, aggregate_id, "
                        + "aggregate_version, event_type, topic, payload, correlation_id, occurred_at, status, parked_at) "
                        + "values (gen_random_uuid(), 'Consent', 'CONSENT-X', 0, 'OpenFinance.Consent.Created.v1', "
                        + "'evt.of.consent.v1', '{}'::jsonb, 'NO-REASON', now(), 'PARKED', now())"))
                .hasMessageContaining("ck_outbox_parked_reason");
    }

    @Test
    void anUnpublishedRowGoesOnlyToTheConsentAggregateTopic() {
        assertThatThrownBy(() -> insertOutbox("PER-EVENT-TOPIC", "CONSENT-OLD-TOPIC", "PENDING", null,
                "evt.of.consent.created.v1")).hasMessageContaining("ck_outbox_aggregate_topic");
        insertOutbox("AGGREGATE-TOPIC", "CONSENT-NEW-TOPIC", "PENDING", null, "evt.of.consent.v1");
    }

    @Test
    void oldestPendingAgeCountsFromEnqueueingNotFromTheEventTime() {
        assertThat(outbox.oldestPendingEnqueuedAt()).as("no pending rows").isNull();
        insertOutbox("BACKFILLED", "CONSENT-OLD", "PENDING", null);
        jdbc.update("update " + SCHEMA + "outbox_event set occurred_at = now() - interval '200 days', "
                + "enqueued_at = now() - interval '120 seconds' where correlation_id = 'BACKFILLED'");
        insertOutbox("PARKED-OLD", "CONSENT-PARKED", "PARKED", Instant.now());
        jdbc.update("update " + SCHEMA + "outbox_event set enqueued_at = now() - interval '9 days' "
                + "where correlation_id = 'PARKED-OLD'");

        long ageSeconds = java.time.Duration.between(outbox.oldestPendingEnqueuedAt(), Instant.now()).toSeconds();
        assertThat(ageSeconds).isBetween(119L, 180L);
    }

    private void insertOutbox(String marker, String consentId, String status, Instant parkedAt) {
        insertOutbox(marker, consentId, status, parkedAt, "evt.of.consent.v1");
    }

    private void insertOutbox(String marker, String consentId, String status, Instant parkedAt, String topic) {
        jdbc.update("insert into " + SCHEMA + "outbox_event (event_id, aggregate_type, aggregate_id, aggregate_version, "
                        + "event_type, topic, payload, correlation_id, occurred_at, status, parked_at, parked_reason) "
                        + "values (gen_random_uuid(), 'Consent', ?, 0, 'OpenFinance.Consent.Created.v1', "
                        + "?, '{}'::jsonb, ?, now(), ?, ?, ?)",
                consentId, topic, marker, status,
                parkedAt == null ? null : java.sql.Timestamp.from(parkedAt),
                parkedAt == null ? null : "test fixture");
    }

    private static CreateConsentCommand command(String customerId, Set<String> accountIds) {
        return new CreateConsentCommand(customerId, "TPP-REGULATED", Set.of("ReadAccounts", "ReadBalances"), accountIds,
                "Regulated account access", Instant.now().plus(1, ChronoUnit.HOURS));
    }

    private static String challenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private long count(String table) {
        Long count = jdbc.queryForObject("select count(*) from " + SCHEMA + table, Long.class);
        return count == null ? 0 : count;
    }
}
