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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * GET /api/v1/consents/{id}: the minimal consent view for allow-listed
 * payment services calling with a client-credentials token (no DPoP).
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentServiceViewApiIntegrationTest.TestApplication.class,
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
class ConsentServiceViewApiIntegrationTest {

    private static final String TPP = "tpp.TPP-SV-01";
    private static final String BULK_PAYMENTS = "svc.svc-pay-bulk-orchestration";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void allowListedPaymentServiceGetsTheMinimalViewOfAnAuthorizedConsent() throws Exception {
        String consentId = createConsent("CUST-SV-1");
        mockMvc.perform(post("/api/v1/consents/{id}/authorize", consentId).with(bearer("psu.CUST-SV-1"))
                        .contentType("application/json").content("{\"accountIds\":[\"ACC-SV-1\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer(BULK_PAYMENTS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.consentId").value(consentId))
                .andExpect(jsonPath("$.participantId").value("TPP-SV-01"))
                .andExpect(jsonPath("$.customerId").value("CUST-SV-1"))
                .andExpect(jsonPath("$.scopes", containsInAnyOrder("READACCOUNTS", "READBALANCES")))
                .andExpect(jsonPath("$.accountIds[0]").value("ACC-SV-1"))
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.expiresAt").exists())
                .andExpect(jsonPath("$.usable").value(true))
                .andExpect(jsonPath("$.purpose").doesNotExist())
                .andExpect(jsonPath("$.revocationReason").doesNotExist());
    }

    @Test
    void recurringMandatesReadsTheViewToBindAMandate() throws Exception {
        String consentId = createConsent("CUST-SV-5");
        mockMvc.perform(post("/api/v1/consents/{id}/authorize", consentId).with(bearer("psu.CUST-SV-5"))
                        .contentType("application/json").content("{\"accountIds\":[\"ACC-SV-1\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer("svc.svc-pay-recurring-mandates")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value("CUST-SV-5"))
                .andExpect(jsonPath("$.accountIds[0]").value("ACC-SV-1"))
                .andExpect(jsonPath("$.usable").value(true));
    }

    @Test
    void pendingConsentIsNotUsable() throws Exception {
        String consentId = createConsent("CUST-SV-2");

        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer(BULK_PAYMENTS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.usable").value(false));
    }

    @Test
    void paymentServicesNotYetConfirmedAreNotOnTheDefaultAllowList() throws Exception {
        String consentId = createConsent("CUST-SV-4");

        for (String unconfirmed : new String[] {"svc-pay-initiation-settlement", "svc-pay-request-to-pay"}) {
            mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer("svc." + unconfirmed)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void unknownConsentIsNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/consents/{id}", "CONSENT-NOPE").with(bearer(BULK_PAYMENTS)))
                .andExpect(status().isNotFound());
    }

    @Test
    void serviceNotOnTheAllowListIsForbidden() throws Exception {
        String consentId = createConsent("CUST-SV-3");

        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer("svc.svc-of-retail-data")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void allowListedClientWithoutTheServiceRoleIsForbidden() throws Exception {
        String consentId = createConsent("CUST-SV-4");

        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer("tpp.svc-pay-bulk-orchestration")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer("psu.CUST-SV-4")))
                .andExpect(status().isForbidden());
    }

    @Test
    void tokenForAnotherAudienceIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/consents/{id}", "CONSENT-ANY").with(bearer("wrongaud.svc-pay-bulk-orchestration")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/open-finance/v1/consents/{id}", "CONSENT-ANY").with(bearer("wrongaud.svc-pay-bulk-orchestration")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void requestWithoutATokenIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/consents/{id}", "CONSENT-ANY"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void tppStillNeedsDpopOnTheConsentApi() throws Exception {
        String consentId = createConsent("CUST-SV-5");

        mockMvc.perform(get("/open-finance/v1/consents/{id}", consentId).with(bearer(TPP)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_DPOP_PROOF"));
        mockMvc.perform(get("/open-finance/v1/consents/{id}", consentId).with(dpop(TPP)))
                .andExpect(status().isOk());
    }

    @Test
    void serviceViewIsNotOfferedOnTheTppFacingPath() throws Exception {
        String consentId = createConsent("CUST-SV-6");

        mockMvc.perform(get("/open-finance/v1/consents/{id}", consentId).with(bearer(BULK_PAYMENTS)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/consents/{id}", consentId).with(bearer(TPP)))
                .andExpect(status().isForbidden());
    }

    private String createConsent(String customerId) throws Exception {
        String body = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"customerId":"%s","participantId":"TPP-SV-01","scopes":["ReadAccounts","ReadBalances"],
                                 "accountIds":["ACC-SV-1"],"purpose":"Service view test","expiresAt":"%s"}
                                """.formatted(customerId, Instant.now().plus(2, ChronoUnit.DAYS))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("consentId").asText();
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
