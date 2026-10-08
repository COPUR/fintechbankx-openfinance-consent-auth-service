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
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.ResponseEntity;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.ConsentExceptionHandler;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.bearer;
import static com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport.dpop;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Malformed requests are the caller's fault: 400 with the standard error body,
 * never the catch-all 500 (regression OF-CON-04 and OF-CON-05). Messages name
 * fields only and never echo submitted values.
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentRequestValidationApiIntegrationTest.TestApplication.class,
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
class ConsentRequestValidationApiIntegrationTest {

    private static final String TPP = "tpp.TPP-VAL-01";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createWithoutACustomerIsABadRequest() throws Exception {
        mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"participantId":"TPP-VAL-01","scopes":["ReadAccounts"],"purpose":"PFM","expiresAt":"%s"}
                                """.formatted(Instant.now().plus(2, ChronoUnit.DAYS))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(containsString("customerId")))
                .andExpect(jsonPath("$.interactionId").exists());
    }

    @Test
    void revokeWithABlankReasonIsABadRequest() throws Exception {
        String consentId = createConsent("CUST-VAL-1");

        mockMvc.perform(patch("/open-finance/v1/consents/{consentId}/revoke", consentId).with(dpop(TPP))
                        .contentType("application/json")
                        .content("{\"reason\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(containsString("reason")));
    }

    @Test
    void aMalformedBodyIsABadRequestAndIsNotEchoed() throws Exception {
        mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("{\"customerId\": \"CUST-SECRET-42\", "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(containsString("CUST-SECRET-42"))));
    }

    @Test
    void aMissingInteractionIdHeaderIsABadRequest() throws Exception {
        mockMvc.perform(get("/open-finance/v1/consents/{consentId}", "CONSENT-1").with(dpop(TPP))
                        .with(request -> {
                            request.removeHeader("X-FAPI-Interaction-ID");
                            return request;
                        }))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value(containsString("X-FAPI-Interaction-ID")));
    }

    @Test
    void aConstraintViolationOnAParameterIsABadRequest() throws Exception {
        mockMvc.perform(get("/open-finance/v1/consents").with(dpop(TPP)).param("customerId", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void aParameterOfTheWrongTypeIsABadRequestThatNamesOnlyTheParameter() throws Exception {
        MethodArgumentTypeMismatchException mismatch = new MethodArgumentTypeMismatchException(
                "CUST-SECRET-42", Integer.class, "limit",
                new MethodParameter(Object.class.getMethod("equals", Object.class), 0), null);

        ResponseEntity<ErrorResponse> response = new ConsentExceptionHandler()
                .handleInvalidRequest(mismatch, new MockHttpServletRequest());

        org.assertj.core.api.Assertions.assertThat(response.getStatusCode().value()).isEqualTo(400);
        org.assertj.core.api.Assertions.assertThat(response.getBody().message())
                .contains("limit").doesNotContain("CUST-SECRET-42");
    }

    @Test
    void aRealFailureIsStillAnInternalError() {
        ResponseEntity<ErrorResponse> response = new ConsentExceptionHandler()
                .handleUnexpected(new NullPointerException(), new MockHttpServletRequest());

        org.assertj.core.api.Assertions.assertThat(response.getStatusCode().value()).isEqualTo(500);
    }

    private String createConsent(String customerId) throws Exception {
        String body = mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content("""
                                {"customerId":"%s","participantId":"TPP-VAL-01","scopes":["ReadAccounts"],
                                 "purpose":"Validation","expiresAt":"%s"}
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
