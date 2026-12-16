package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.config;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@ActiveProfiles("test")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "management.server.port="
)
@AutoConfigureMockMvc
class InternalSecurityChainTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void internalEndpointsFailClosedWithoutBearerTokenAndUnknownPathsAreDenied() throws Exception {
        mockMvc.perform(get("/internal/v1/business"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/internal/v1/logout"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/internal/v1/system/secrets/ANY"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/internal/v1/unmapped"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/unknown-route"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/env"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/oauth2/unmapped"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    void internalSecurityConfigurationUsesSecurityMatcherAndDenyAllFallback() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/jwtlifecycle/config/InternalSecurityConfiguration.java"));
        assertThat(source)
                .contains(".securityMatcher(\"/internal/v1/**\")")
                .contains(".anyRequest().denyAll()")
                .doesNotContain(".anyRequest().permitAll()");
    }
}
