package com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.security;

import com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.config.InternalSecurityProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfiguredInternalCredentialAdapterTest {

    @Test
    void shouldMatchOnlyConfiguredCredentials() {
        InternalSecurityProperties properties = new InternalSecurityProperties();
        properties.setInternalUsername("svc-user");
        properties.setInternalPassword("svc-pass");
        ConfiguredInternalCredentialAdapter adapter = new ConfiguredInternalCredentialAdapter(properties);

        assertThat(adapter.matches("svc-user", "svc-pass")).isTrue();
        assertThat(adapter.matches("svc-user", "bad-pass")).isFalse();
        assertThat(adapter.matches("other-user", "svc-pass")).isFalse();
        assertThat(adapter.matches(null, "svc-pass")).isFalse();
    }

    @Test
    void shouldRejectRuntimeManagedSentinelCredentials() {
        InternalSecurityProperties defaultUser = new InternalSecurityProperties();
        defaultUser.setInternalPassword("configured-pass");
        assertThatThrownBy(() -> new ConfiguredInternalCredentialAdapter(defaultUser))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RUNTIME_MANAGED");

        InternalSecurityProperties defaultPass = new InternalSecurityProperties();
        defaultPass.setInternalUsername("configured-user");
        assertThatThrownBy(() -> new ConfiguredInternalCredentialAdapter(defaultPass))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RUNTIME_MANAGED");
    }
}
