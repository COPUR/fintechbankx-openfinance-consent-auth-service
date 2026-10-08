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
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The TPP only requests accounts; the PSU selects them when authorizing. A TPP
 * that lists someone else's account id therefore gains nothing: the consent is
 * bound to the PSU's selection, which must be a subset of the request.
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentAccountSelectionApiIntegrationTest.TestApplication.class,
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
class ConsentAccountSelectionApiIntegrationTest {

    private static final String TPP = "tpp.TPP-SEL-01";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void tppRequestedAccountsAreNotBoundBeforeThePsuSelectsThem() throws Exception {
        String consentId = createConsent("CUST-SEL-1001", "[\"ACC-VICTIM-9\", \"ACC-OWN-1\"]");

        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountIds.length()").value(0))
                .andExpect(jsonPath("$.requestedAccountIds.length()").value(2));
    }

    @Test
    void authorizingAnAccountReadingConsentWithoutASelectionIsRejected() throws Exception {
        String consentId = createConsent("CUST-SEL-1002", "[\"ACC-VICTIM-9\", \"ACC-OWN-1\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-SEL-1002")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("select at least one account")));
    }

    @Test
    void thePsuSelectionIsTheBindingNotTheTppRequest() throws Exception {
        String consentId = createConsent("CUST-SEL-1003", "[\"ACC-VICTIM-9\", \"ACC-OWN-1\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-SEL-1003"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-OWN-1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.accountIds.length()").value(1))
                .andExpect(jsonPath("$.accountIds[0]").value("ACC-OWN-1"));
    }

    @Test
    void aSelectionOutsideTheTppRequestIsRejected() throws Exception {
        String consentId = createConsent("CUST-SEL-1004", "[\"ACC-OWN-1\"]");

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-SEL-1004"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-OWN-1\", \"ACC-OWN-2\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("requested by the participant")));
    }

    private String createConsent(String customerId, String accountIdsJson) throws Exception {
        String body = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"customerId":"%s","participantId":"TPP-SEL-01","scopes":["ReadAccounts","ReadBalances"],
                                 "accountIds":%s,"purpose":"Account selection","expiresAt":"%s"}
                                """.formatted(customerId, accountIdsJson, Instant.now().plus(2, ChronoUnit.DAYS))))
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
