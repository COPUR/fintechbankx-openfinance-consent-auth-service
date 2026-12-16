package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DpopPropertiesTest {

    @Test
    void shouldBuildExpectedHtuFromConfiguredBaseUrlAndPath() {
        DpopProperties properties = new DpopProperties(true, null, null, null, "https://api.test.example/");

        assertThat(properties.expectedHtu("/open-finance/v1/consents"))
                .isEqualTo("https://api.test.example/open-finance/v1/consents");
    }

    @Test
    void shouldDefaultToLocalBaseUrlWhenUnset() {
        assertThat(new DpopProperties(true, null, null, null, null).publicBaseUrl())
                .isEqualTo("http://localhost:8080");
    }

    @Test
    void shouldRefuseBlankOrNonOriginBaseUrl() {
        assertThatThrownBy(() -> new DpopProperties(true, null, null, null, " "))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must be set");
        assertThatThrownBy(() -> new DpopProperties(true, null, null, null, "api.test.example"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DpopProperties(true, null, null, null, "https://api.test.example/?a=b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DpopProperties(true, null, null, null, "https://api.test.example/#x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DpopProperties(true, null, null, null, "https://bad host"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
