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
import java.util.UUID;

import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.bearer;
import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.dpop;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Consent API through the real security chain: token audience/issuer handled by the
 * (test) decoder, DPoP proofs validated, ownership derived from the token.
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentManagementApiIntegrationTest.TestApplication.class,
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
class ConsentManagementApiIntegrationTest {

    private static final String TPP = "tpp.TPP-IT-01";
    private static final String CUSTOMER_ID = "CUST-IT-1001";
    private static final String PSU = "psu." + CUSTOMER_ID;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void shouldCreateAuthorizeListAndRevokeConsentViaApi() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", CUSTOMER_ID);

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer(PSU))
                        .contentType("application/json").content("{\"accountIds\":[\"ACC-IT-1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.active").value(true));

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.accountIds[0]").value("ACC-IT-1"))
                .andExpect(jsonPath("$.customerId").value(CUSTOMER_ID));

        mockMvc.perform(get("/api/v1/consents").param("customerId", CUSTOMER_ID).with(bearer(PSU)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].consentId").value(consentId));

        mockMvc.perform(patch("/open-finance/v1/consents/{consentId}/revoke", consentId).with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"reason":"Customer requested revocation"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.active").value(false));
    }

    @Test
    void shouldHideAConsentFromAForeignTppAndForeignCustomer() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", "CUST-IT-2001");

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop("tpp.TPP-FOREIGN")))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/open-finance/v1/consents/{consentId}/revoke", consentId).with(dpop("tpp.TPP-FOREIGN"))
                        .contentType("application/json").content("{\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-OTHER")))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/open-finance/v1/consents").param("customerId", "CUST-IT-2001").with(dpop("tpp.TPP-FOREIGN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void shouldForbidCreatingAConsentInAnotherTppsName() throws Exception {
        mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content(createPayload("TPP-SOMEONE-ELSE", "CUST-IT-3001")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void shouldForbidTheTppFromAuthorizingOnBehalfOfTheCustomer() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", "CUST-IT-4001");

        mockMvc.perform(post("/open-finance/v1/consents/{consentId}/authorize", consentId).with(dpop(TPP)))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldRejectBearerTokensOnTheTppFacingPathWhoeverTheCallerIs() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", "CUST-IT-5001");

        // DPoP applies by path: /open-finance/v1/** is TPP-facing, so Bearer is 401 even for
        // internal services and first-party channels (they use /api/v1/**).
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(bearer("svc.svc-pay-bulk-orchestration")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_DPOP_PROOF"));
        mockMvc.perform(post("/open-finance/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-IT-5001")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/open-finance/v1/consents").param("customerId", "CUST-IT-5001").with(bearer("psu.CUST-IT-5001")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldLetTheOwningCustomerRevokeThroughTheFirstPartyApi() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", "CUST-IT-5101");

        mockMvc.perform(patch("/api/v1/consents/{consentId}/revoke", consentId).with(bearer("psu.CUST-IT-5102"))
                        .contentType("application/json").content("{\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/api/v1/consents/{consentId}/revoke", consentId).with(bearer("psu.CUST-IT-5101"))
                        .contentType("application/json").content("{\"reason\":\"no longer needed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
    }

    @Test
    void shouldKeepTppsAndServicesOffTheFirstPartyApi() throws Exception {
        String consentId = createConsent(TPP, "TPP-IT-01", "CUST-IT-5201");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer(TPP)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/consents").param("customerId", "CUST-IT-5201").with(bearer("svc.svc-pay-bulk-orchestration")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/consents").param("customerId", "CUST-IT-5201").with(bearer("psu.CUST-IT-5201")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].consentId").value(consentId));
        mockMvc.perform(get("/api/v1/consents").param("customerId", "CUST-IT-5201").with(bearer("psu.CUST-IT-5299")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void shouldRejectTppRequestsWithoutAValidDpopProof() throws Exception {
        String url = "http://localhost/open-finance/v1/consents";

        mockMvc.perform(post("/open-finance/v1/consents").with(bearer(TPP))
                        .contentType("application/json").content(createPayload("TPP-IT-01", "CUST-IT-6001")))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("DPoP")))
                .andExpect(jsonPath("$.code").value("INVALID_DPOP_PROOF"));

        mockMvc.perform(post("/open-finance/v1/consents")
                        .header("Authorization", "DPoP " + TPP)
                        .header("DPoP", DpopTestSupport.proofWithOtherKey("POST", url, TPP))
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .contentType("application/json").content(createPayload("TPP-IT-01", "CUST-IT-6001")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("cnf.jkt")));

        mockMvc.perform(post("/open-finance/v1/consents").with(dpop("tppunbound.TPP-IT-01"))
                        .contentType("application/json").content(createPayload("TPP-IT-01", "CUST-IT-6001")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("not DPoP-bound")));
    }

    @Test
    void shouldRejectAReplayedProof() throws Exception {
        String url = "http://localhost/open-finance/v1/consents";
        String proof = DpopTestSupport.proof("GET", url, TPP);

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = mockMvc.perform(get("/open-finance/v1/consents").param("customerId", "CUST-IT-7001")
                    .header("Authorization", "DPoP " + TPP)
                    .header("DPoP", proof)
                    .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString()));
            if (attempt == 0) {
                result.andExpect(status().isOk());
            } else {
                result.andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("already been used")));
            }
        }
    }

    @Test
    void shouldRejectRequestsWithoutAToken() throws Exception {
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", "CONSENT-ANY"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", "CONSENT-ANY")
                        .header("Authorization", "DPoP not-a-known-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectConsentWithInvalidPermissions() throws Exception {
        mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"customerId":"CUST-IT-1002","participantId":"TPP-IT-01","scopes":["ReadAdminData"],
                                 "purpose":"Invalid scope test","expiresAt":"%s"}
                                """.formatted(Instant.now().plus(1, ChronoUnit.DAYS))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("invalid scope")));
    }

    private String createConsent(String token, String participantId, String customerId) throws Exception {
        String body = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(token))
                        .contentType("application/json")
                        .content(createPayload(participantId, customerId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        String consentId = objectMapper.readTree(body).path("consentId").asText();
        assertThat(consentId).startsWith("CONSENT-");
        return consentId;
    }

    private static String createPayload(String participantId, String customerId) {
        return """
                {
                  "customerId": "%s",
                  "participantId": "%s",
                  "scopes": ["ReadAccounts", "ReadBalances"],
                  "accountIds": ["ACC-IT-1"],
                  "purpose": "Integration test consent",
                  "expiresAt": "%s"
                }
                """.formatted(customerId, participantId, Instant.now().plus(2, ChronoUnit.DAYS));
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
            // Other tests' nested @SpringBootConfiguration classes live in these packages too.
            excludeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = SpringBootConfiguration.class))
    @Import(DpopTestSupport.TestTokens.class)
    static class TestApplication {
    }
}
