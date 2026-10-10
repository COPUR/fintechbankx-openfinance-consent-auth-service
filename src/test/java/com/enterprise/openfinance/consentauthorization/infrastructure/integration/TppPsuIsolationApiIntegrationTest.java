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

import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.dpop;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A TPP token is a TPP token even when it carries the PSU's customer_id: the TPP
 * sees, lists and revokes only its own consents and never authorizes one; only
 * the customer authorizes, in the first-party journey (/api/v1). Service-role
 * clients never use the TPP API.
 */
@Tag("integration")
@SpringBootTest(
        classes = TppPsuIsolationApiIntegrationTest.TestApplication.class,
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
class TppPsuIsolationApiIntegrationTest {

    private static final String CUSTOMER = "CUST-ISO-1";
    private static final String TPP_A = "tpppsu.TPP-A~" + CUSTOMER;
    private static final String TPP_B = "tpp.TPP-B";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void aTppTokenCarryingTheCustomerIdCannotAuthorizeItsOwnConsent() throws Exception {
        String consentOfA = createConsent(TPP_A, "TPP-A");

        mockMvc.perform(post("/open-finance/v1/consents/{consentId}/authorize", consentOfA).with(dpop(TPP_A)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentOfA).with(dpop(TPP_A)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void aTppTokenCarryingTheCustomerIdCannotReadAnotherTppsConsentOfThatCustomer() throws Exception {
        String consentOfB = createConsent(TPP_B, "TPP-B");

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentOfB).with(dpop(TPP_A)))
                .andExpect(status().isNotFound());
    }

    @Test
    void aTppTokenCarryingTheCustomerIdListsOnlyItsOwnConsentsOfThatCustomer() throws Exception {
        String consentOfA = createConsent(TPP_A, "TPP-A");
        createConsent(TPP_B, "TPP-B");

        mockMvc.perform(get("/open-finance/v1/consents").param("customerId", CUSTOMER).with(dpop(TPP_A)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.participantId != 'TPP-A')]").isEmpty())
                .andExpect(jsonPath("$[?(@.consentId == '" + consentOfA + "')]").isNotEmpty());
    }

    @Test
    void aTppTokenCarryingTheCustomerIdCannotRevokeAnotherTppsConsent() throws Exception {
        String consentOfB = createConsent(TPP_B, "TPP-B");

        mockMvc.perform(patch("/open-finance/v1/consents/{consentId}/revoke", consentOfB).with(dpop(TPP_A))
                        .contentType("application/json").content("{\"reason\":\"not mine\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentOfB).with(dpop(TPP_B)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void anUnknownConsentAndAnotherTppsConsentAnswerTheSame404Body() throws Exception {
        String consentOfB = createConsent(TPP_B, "TPP-B");

        for (String consentId : new String[] {"CONSENT-DOES-NOT-EXIST", consentOfB}) {
            expectNotFoundBody(mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId)
                    .with(dpop(TPP_A)).header("X-FAPI-Interaction-ID", "IA-GET")), "IA-GET");
            expectNotFoundBody(mockMvc.perform(post("/open-finance/v1/consents/{consentId}/authorize", consentId)
                    .with(dpop(TPP_A)).header("X-FAPI-Interaction-ID", "IA-AUTH")), "IA-AUTH");
            expectNotFoundBody(mockMvc.perform(patch("/open-finance/v1/consents/{consentId}/revoke", consentId)
                    .with(dpop(TPP_A)).header("X-FAPI-Interaction-ID", "IA-REVOKE")
                    .contentType("application/json").content("{\"reason\":\"probe\"}")), "IA-REVOKE");
        }
    }

    private static void expectNotFoundBody(org.springframework.test.web.servlet.ResultActions response,
                                           String interactionId) throws Exception {
        response.andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("consent not found"))
                .andExpect(jsonPath("$.interactionId").value(interactionId));
    }

    @Test
    void serviceRoleTokensAreRejectedOnTheTppApi() throws Exception {
        String consentOfB = createConsent(TPP_B, "TPP-B");

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentOfB).with(dpop("svcdpop.svc-pay-bulk-orchestration")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentOfB).with(dpop("svcdpop.svc-not-allow-listed")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/open-finance/v1/consents").param("customerId", CUSTOMER).with(dpop("svcdpop.svc-not-allow-listed")))
                .andExpect(status().isForbidden());
    }

    private String createConsent(String token, String participantId) throws Exception {
        String body = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(token))
                        .contentType("application/json")
                        .content("""
                                {"customerId":"%s","participantId":"%s","scopes":["InitiatePayments"],
                                 "purpose":"Isolation","expiresAt":"%s"}
                                """.formatted(CUSTOMER, participantId, Instant.now().plus(2, ChronoUnit.DAYS))))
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
