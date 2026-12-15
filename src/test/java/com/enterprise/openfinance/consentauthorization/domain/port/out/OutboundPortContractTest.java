package com.enterprise.openfinance.consentauthorization.domain.port.out;

import com.enterprise.openfinance.consentauthorization.infrastructure.persistence.InMemoryAuthorizationCodeStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.persistence.InMemoryConsentStore;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.SoftHsmProperties;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.SoftHsmSha256HashAdapter;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.domain.port.out.InternalCredentialPort;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.domain.port.out.InternalJwtPort;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.domain.port.out.InternalSystemSecretPort;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.domain.port.out.InternalTokenSessionPort;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.infrastructure.persistence.InMemoryInternalSystemSecretAdapter;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.infrastructure.persistence.InMemoryInternalTokenSessionAdapter;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.infrastructure.security.ConfiguredInternalCredentialAdapter;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.infrastructure.security.NimbusHmacJwtAdapter;
import com.enterprise.openfinance.consentauthorization.jwtlifecycle.infrastructure.config.InternalSecurityProperties;
import com.nimbusds.jose.JOSEException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class OutboundPortContractTest {

    @Test
    void consentAndPkceAdaptersImplementOutboundPorts() {
        ConsentStore consents = new InMemoryConsentStore();
        AuthorizationCodeStore codes = new InMemoryAuthorizationCodeStore();
        SoftHsmProperties properties = new SoftHsmProperties();
        properties.setEnabled(false);
        properties.setFallbackToJdk(false);
        PkceHashPort hash = new SoftHsmSha256HashAdapter(properties);

        assertThat(consents).isInstanceOf(ConsentStore.class);
        assertThat(codes).isInstanceOf(AuthorizationCodeStore.class);
        assertThat(hash.sha256("challenge".getBytes(StandardCharsets.UTF_8))).hasSize(32);
    }

    @Test
    void jwtLifecycleAdaptersImplementOutboundPorts() throws JOSEException {
        InternalSystemSecretPort secrets = new InMemoryInternalSystemSecretAdapter();
        InternalTokenSessionPort sessions = new InMemoryInternalTokenSessionAdapter();
        InternalSecurityProperties properties = new InternalSecurityProperties();
        properties.setJwtHmacSecret("0123456789abcdef0123456789abcdef");
        properties.setInternalUsername("svc");
        properties.setInternalPassword("secret");
        InternalCredentialPort credentials = new ConfiguredInternalCredentialAdapter(properties);
        InternalJwtPort jwt = new NimbusHmacJwtAdapter(properties);

        assertThat(secrets).isInstanceOf(InternalSystemSecretPort.class);
        assertThat(sessions).isInstanceOf(InternalTokenSessionPort.class);
        assertThat(credentials.matches("svc", "secret")).isTrue();
        assertThat(jwt).isInstanceOf(InternalJwtPort.class);
    }
}
