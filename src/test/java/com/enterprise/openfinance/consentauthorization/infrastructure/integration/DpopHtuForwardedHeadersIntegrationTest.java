package com.enterprise.openfinance.consentauthorization.infrastructure.integration;

import com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RFC 9449 htu is checked against the configured public base URL plus the request
 * path. Host and X-Forwarded-* headers are client-controlled and must not change the
 * URL a proof is accepted for.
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
                "openfinance.internal.secrets.storage=memory",
                "openfinance.security.dpop.public-base-url=https://api.test.example"
        }
)
@AutoConfigureMockMvc
class DpopHtuForwardedHeadersIntegrationTest {

    private static final String TPP = "tpp.TPP-FWD-01";
    private static final String PATH = "/open-finance/v1/consents";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void shouldRejectProofForForwardedHostSuppliedByClient() throws Exception {
        mockMvc.perform(createConsent("http://evil.example" + PATH)
                        .header("X-Forwarded-Host", "evil.example")
                        .header("X-Forwarded-Proto", "http"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_DPOP_PROOF"));
    }

    @Test
    void shouldAcceptProofForConfiguredBaseUrlWhateverForwardedHostSays() throws Exception {
        mockMvc.perform(createConsent("https://api.test.example" + PATH)
                        .header("X-Forwarded-Host", "other.example")
                        .header("X-Forwarded-Proto", "http")
                        .header("X-Forwarded-Port", "8443"))
                .andExpect(status().isCreated());
    }

    @Test
    void shouldRejectProofWhosePortDiffersFromConfiguredBaseUrl() throws Exception {
        mockMvc.perform(createConsent("https://api.test.example:8443" + PATH))
                .andExpect(status().isUnauthorized());
    }

    private static MockHttpServletRequestBuilder createConsent(String htu) {
        return post(PATH)
                .header("Authorization", "DPoP " + TPP)
                .header("DPoP", DpopTestSupport.proof("POST", htu, TPP))
                .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                .contentType("application/json")
                .content("""
                        {
                          "customerId": "CUST-FWD-1",
                          "participantId": "TPP-FWD-01",
                          "scopes": ["ReadAccounts"],
                          "accountIds": ["ACC-FWD-1"],
                          "purpose": "Forwarded header test",
                          "expiresAt": "%s"
                        }
                        """.formatted(Instant.now().plus(2, ChronoUnit.DAYS)));
    }
}
