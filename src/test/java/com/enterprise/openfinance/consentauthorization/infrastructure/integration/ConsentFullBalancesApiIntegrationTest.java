package com.enterprise.openfinance.consentauthorization.infrastructure.integration;

import com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.bearer;
import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.dpop;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Balances stay masked unless the customer explicitly allows full amounts when
 * authorizing in the bank's own channel (POST /api/v1/consents/{id}/authorize,
 * fullBalances). Absent or null means masked; the TPP can never set it.
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentFullBalancesApiIntegrationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.profiles.active=test",
                "openfinance.consent.persistence.mode=inmemory",
                "openfinance.outbox.enabled=false",
                "openfinance.internal.tokens.storage=memory",
                "openfinance.internal.secrets.storage=memory"
        }
)
@AutoConfigureMockMvc
class ConsentFullBalancesApiIntegrationTest {

    private static final String TPP = "tpp.TPP-FB-01";
    private static final String BULK_PAYMENTS = "svc.svc-pay-bulk-orchestration";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void theCustomerAllowsFullBalancesAndEveryReaderSeesTheGrant() throws Exception {
        String consentId = createConsent("CUST-FB-1001", "[\"ReadAccounts\",\"ReadBalances\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-FB-1001"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-1\"],\"fullBalances\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.fullBalancesGranted").value(true));

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullBalancesGranted").value(true));
        mockMvc.perform(get("/api/v1/consents/{consentId}", consentId).with(bearer(BULK_PAYMENTS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullBalancesGranted").value(true));
    }

    @Test
    void withoutFullBalancesTheConsentIsMasked() throws Exception {
        String omitted = createConsent("CUST-FB-1002", "[\"ReadBalances\"]");
        String nullValue = createConsent("CUST-FB-1002", "[\"ReadBalances\"]");
        String explicitFalse = createConsent("CUST-FB-1002", "[\"ReadBalances\"]");

        authorize(omitted, "{\"accountIds\":[\"ACC-FB-2\"]}");
        authorize(nullValue, "{\"accountIds\":[\"ACC-FB-2\"],\"fullBalances\":null}");
        authorize(explicitFalse, "{\"accountIds\":[\"ACC-FB-2\"],\"fullBalances\":false}");

        for (String consentId : new String[] {omitted, nullValue, explicitFalse}) {
            mockMvc.perform(get("/api/v1/consents/{consentId}", consentId).with(bearer(BULK_PAYMENTS)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.usable").value(true))
                    .andExpect(jsonPath("$.fullBalancesGranted").value(false));
        }
    }

    @Test
    void aPendingConsentIsMasked() throws Exception {
        String consentId = createConsent("CUST-FB-1003", "[\"ReadBalances\"]");

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullBalancesGranted").value(false));
    }

    @Test
    void fullBalancesWithoutTheReadBalancesScopeIsABadRequest() throws Exception {
        String consentId = createConsent("CUST-FB-1004", "[\"ReadAccounts\",\"ReadTransactions\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-FB-1004"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-4\"],\"fullBalances\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("fullBalances requires the ReadBalances scope"));

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.fullBalancesGranted").value(false));
    }

    @Test
    void theGrantCannotBeChangedOnceAuthorized() throws Exception {
        String consentId = createConsent("CUST-FB-1005", "[\"ReadBalances\"]");
        authorize(consentId, "{\"accountIds\":[\"ACC-FB-5\"],\"fullBalances\":true}");

        authorize(consentId, "{\"accountIds\":[\"ACC-FB-5\"],\"fullBalances\":true}");
        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-FB-1005"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-5\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("consent is already authorized; its full-balances grant cannot be changed"));

        mockMvc.perform(get("/api/v1/consents/{consentId}", consentId).with(bearer(BULK_PAYMENTS)))
                .andExpect(jsonPath("$.fullBalancesGranted").value(true));
    }

    @Test
    void aNonBooleanFullBalancesIsRejectedWithoutEchoingIt() throws Exception {
        String consentId = createConsent("CUST-FB-1006", "[\"ReadBalances\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-FB-1006"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-6\"],\"fullBalances\":\"everything\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("request body is missing or malformed"));
    }

    @Test
    void theTppCannotSetFullBalancesOnAnyEndpoint() throws Exception {
        String consentId = createConsentWithBody("""
                {"customerId":"CUST-FB-1007","participantId":"TPP-FB-01","scopes":["ReadBalances"],
                 "purpose":"Treasury","expiresAt":"%s","fullBalances":true,"fullBalancesGranted":true}
                """.formatted(Instant.now().plus(2, ChronoUnit.DAYS)));

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(jsonPath("$.fullBalancesGranted").value(false));
        mockMvc.perform(post("/open-finance/v1/consents/{consentId}/authorize", consentId).with(dpop(TPP))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-7\"],\"fullBalances\":true}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(dpop(TPP))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-FB-7\"],\"fullBalances\":true}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.fullBalancesGranted").value(false));
    }

    private void authorize(String consentId, String body) throws Exception {
        String customerId = objectMapper.readTree(mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId)
                .with(dpop(TPP))).andReturn().getResponse().getContentAsString()).path("customerId").asText();
        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu." + customerId))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk());
    }

    private String createConsent(String customerId, String scopesJson) throws Exception {
        return createConsentWithBody("""
                {"customerId":"%s","participantId":"TPP-FB-01","scopes":%s,
                 "purpose":"Treasury","expiresAt":"%s"}
                """.formatted(customerId, scopesJson, Instant.now().plus(2, ChronoUnit.DAYS)));
    }

    private String createConsentWithBody(String body) throws Exception {
        String response = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fullBalancesGranted").value(false))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("consentId").asText();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class
    })
    @ComponentScan(basePackages = {
            "com.enterprise.openfinance.consentauthorization.application",
            "com.enterprise.openfinance.consentauthorization.infrastructure"
    },
            excludeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = SpringBootConfiguration.class))
    @Import(DpopTestSupport.TestTokens.class)
    static class TestApplication {
    }
}
