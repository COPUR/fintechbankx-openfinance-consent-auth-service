package com.enterprise.openfinance.consentauthorization.infrastructure.integration;

import com.enterprise.openfinance.consentauthorization.infrastructure.security.DpopTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The TPP declares VRP control parameters or a bulk file when it creates the consent;
 * the TPP, the customer's channel (also when authorizing) and the payment services read
 * them back exactly as declared, and nothing changes them. Absent stays absent.
 */
@Tag("integration")
@SpringBootTest(
        classes = ConsentPaymentControlsApiIntegrationTest.TestApplication.class,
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
class ConsentPaymentControlsApiIntegrationTest {

    private static final String TPP = "tpp.TPP-PC-01";
    private static final String MANDATES = "svc.svc-pay-recurring-mandates";
    private static final String SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private static final String VRP_JSON = """
            {"maximumIndividualAmount":"500","currency":"AED",
             "periodicLimits":[{"periodType":"Month","periodAlignment":"Calendar","amount":"2000.5"},
                               {"periodType":"Day","periodAlignment":"Consent","amount":"500.00"}],
             "validFrom":"%s","validTo":"%s"}""";
    private static final String VRP_VIEW = "{\"maximumIndividualAmount\":\"500.00\",\"currency\":\"AED\",\"periodicLimits\":["
            + "{\"periodType\":\"Day\",\"periodAlignment\":\"Consent\",\"amount\":\"500.00\"},"
            + "{\"periodType\":\"Month\",\"periodAlignment\":\"Calendar\",\"amount\":\"2000.50\"}],"
            + "\"validFrom\":\"%s\",\"validTo\":\"%s\"}";
    private static final String BULK_JSON = """
            {"fileHash":"%s","fileType":"CSV","transactionCount":3,"controlSum":"1250.5","currency":"AED"}"""
            .formatted(SHA256);
    private static final String BULK_VIEW = ("{\"fileHash\":\"%s\",\"fileType\":\"CSV\",\"transactionCount\":3,"
            + "\"controlSum\":\"1250.50\",\"currency\":\"AED\"}").formatted(SHA256);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void theDeclaredVrpParametersAreShownToEveryReaderAndSurviveAuthorization() throws Exception {
        Instant from = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        Instant to = from.plus(30, ChronoUnit.DAYS);
        String expected = VRP_VIEW.formatted(from, to);

        JsonNode created = create("CUST-PC-1001", "[\"InitiateVRP\"]",
                ",\"vrpControlParameters\":" + VRP_JSON.formatted(from, to), 201);
        assertThat(created.path("vrpControlParameters").toString()).isEqualTo(expected);
        assertThat(created.has("bulkFileDeclaration")).as("absent, not null").isFalse();
        String consentId = created.path("consentId").asText();

        // What the customer's channel shows before and when authorizing.
        JsonNode listed = read(get("/api/v1/consents").param("customerId", "CUST-PC-1001").with(bearer("psu.CUST-PC-1001"))).get(0);
        assertThat(listed.path("vrpControlParameters").toString()).isEqualTo(expected);
        JsonNode authorized = objectMapper.readTree(mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId)
                        .with(bearer("psu.CUST-PC-1001"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-PC-1\"],\"vrpControlParameters\":{\"maximumIndividualAmount\":\"9999\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andReturn().getResponse().getContentAsString());
        assertThat(authorized.path("vrpControlParameters").toString()).as("authorization changes nothing").isEqualTo(expected);

        JsonNode tppView = read(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)));
        assertThat(tppView.path("vrpControlParameters").toString()).isEqualTo(expected);
        JsonNode serviceView = read(get("/api/v1/consents/{consentId}", consentId).with(bearer(MANDATES)));
        assertThat(serviceView.path("usable").asBoolean()).isTrue();
        assertThat(serviceView.path("vrpControlParameters").toString()).isEqualTo(expected);
        assertThat(serviceView.has("bulkFileDeclaration")).isFalse();
    }

    @Test
    void theDeclaredBulkFileIsShownToEveryReader() throws Exception {
        JsonNode created = create("CUST-PC-1002", "[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":" + BULK_JSON, 201);
        assertThat(created.path("bulkFileDeclaration").toString()).isEqualTo(BULK_VIEW);
        assertThat(created.has("vrpControlParameters")).isFalse();
        String consentId = created.path("consentId").asText();

        mockMvc.perform(post("/api/v1/consents/{consentId}/authorize", consentId).with(bearer("psu.CUST-PC-1002"))
                        .contentType("application/json")
                        .content("{\"accountIds\":[\"ACC-PC-2\"]}"))
                .andExpect(status().isOk());

        assertThat(read(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP)))
                .path("bulkFileDeclaration").toString()).isEqualTo(BULK_VIEW);
        assertThat(read(get("/api/v1/consents/{consentId}", consentId).with(bearer("svc.svc-pay-bulk-orchestration")))
                .path("bulkFileDeclaration").toString()).isEqualTo(BULK_VIEW);
    }

    @Test
    void aConsentWithoutThemShowsNeitherKey() throws Exception {
        JsonNode created = create("CUST-PC-1003", "[\"InitiateVRP\"]", "", 201);
        String consentId = created.path("consentId").asText();

        for (JsonNode view : new JsonNode[] {
                created,
                read(get("/open-finance/v1/consents/{consentId}", consentId).with(dpop(TPP))),
                read(get("/api/v1/consents/{consentId}", consentId).with(bearer(MANDATES)))}) {
            assertThat(view.has("vrpControlParameters")).isFalse();
            assertThat(view.has("bulkFileDeclaration")).isFalse();
        }
    }

    @Test
    void invalidDeclarationsAreBadRequestsWithTheStandardErrorBody() throws Exception {
        Instant from = Instant.now().plus(1, ChronoUnit.HOURS);
        Instant to = from.plus(30, ChronoUnit.DAYS);

        assertBadRequest("[\"InitiatePayments\"]", ",\"vrpControlParameters\":" + VRP_JSON.formatted(from, to),
                "vrpControlParameters require the InitiateVRP scope");
        assertBadRequest("[\"InitiateVRP\"]", ",\"bulkFileDeclaration\":" + BULK_JSON,
                "bulkFileDeclaration requires the InitiateBulkPayments scope");
        assertBadRequest("[\"InitiateVRP\",\"InitiateBulkPayments\"]",
                ",\"vrpControlParameters\":" + VRP_JSON.formatted(from, to) + ",\"bulkFileDeclaration\":" + BULK_JSON,
                "a consent carries either vrpControlParameters or bulkFileDeclaration, not both");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":"
                        + VRP_JSON.formatted(from, to).replace("\"amount\":\"500.00\"", "\"amount\":\"499.99\""),
                "vrpControlParameters.periodicLimits.amount must not be below maximumIndividualAmount");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":"
                        + VRP_JSON.formatted(from, to).replace("\"Day\"", "\"Month\""),
                "vrpControlParameters.periodicLimits must not repeat a periodType");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":"
                        + VRP_JSON.formatted(from, to).replace("\"Day\"", "\"Quarter\""),
                "vrpControlParameters.periodicLimits.periodType must be one of Day, Week, Fortnight, Month, Half-year, Year");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":" + VRP_JSON.formatted(from, to.plus(400, ChronoUnit.DAYS)),
                "vrpControlParameters validTo must not be after the consent's expiresAt");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":"
                        + VRP_JSON.formatted(from, to).replace("\"maximumIndividualAmount\":\"500\"", "\"maximumIndividualAmount\":\"5e2\""),
                "vrpControlParameters.maximumIndividualAmount: must be a decimal amount without sign or exponent");
        assertBadRequest("[\"InitiateVRP\"]", ",\"vrpControlParameters\":"
                        + VRP_JSON.formatted(from, to).replace("\"periodicLimits\"", "\"ignored\""),
                "vrpControlParameters.periodicLimits: must not be empty");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":" + BULK_JSON.replace(SHA256, SHA256.toUpperCase()),
                "bulkFileDeclaration.fileHash must be a SHA-256 digest as 64 lowercase hex characters");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":" + BULK_JSON.replace("\"CSV\"", "\"XML\""),
                "bulkFileDeclaration.fileType must be one of CSV, JSON, PAIN.001");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":"
                        + BULK_JSON.replace("\"transactionCount\":3", "\"transactionCount\":0"),
                "bulkFileDeclaration.transactionCount must be at least 1");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":"
                        + BULK_JSON.replace("\"transactionCount\":3", "\"transactionCount\":2.5"),
                "request body is missing or malformed");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":"
                        + BULK_JSON.replace("\"controlSum\":\"1250.5\"", "\"controlSum\":\"-1\""),
                "bulkFileDeclaration.controlSum: must be a decimal amount without sign or exponent");
        assertBadRequest("[\"InitiateBulkPayments\"]", ",\"bulkFileDeclaration\":" + BULK_JSON.replace("\"AED\"", "\"aed\""),
                "bulkFileDeclaration.currency must be an ISO 4217 currency code");

        mockMvc.perform(get("/open-finance/v1/consents").param("customerId", "CUST-PC-1004").with(dpop(TPP)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    private void assertBadRequest(String scopesJson, String extraFields, String message) throws Exception {
        JsonNode error = create("CUST-PC-1004", scopesJson, extraFields, 400);
        assertThat(error.path("code").asText()).as(message).isEqualTo("INVALID_REQUEST");
        assertThat(error.path("message").asText()).isEqualTo(message);
        assertThat(error.has("interactionId")).isTrue();
        assertThat(error.has("timestamp")).isTrue();
    }

    private JsonNode create(String customerId, String scopesJson, String extraFields, int expectedStatus) throws Exception {
        String body = """
                {"customerId":"%s","participantId":"TPP-PC-01","scopes":%s,
                 "purpose":"Payments","expiresAt":"%s"%s}
                """.formatted(customerId, scopesJson, Instant.now().plus(90, ChronoUnit.DAYS), extraFields);
        return objectMapper.readTree(mockMvc.perform(post("/open-finance/v1/consents").with(dpop(TPP))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode read(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return objectMapper.readTree(mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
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
