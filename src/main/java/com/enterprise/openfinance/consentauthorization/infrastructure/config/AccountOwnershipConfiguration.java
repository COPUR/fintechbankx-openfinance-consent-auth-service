package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import com.enterprise.openfinance.consentauthorization.infrastructure.account.DirectoryAccountOwnershipAdapter;
import com.enterprise.openfinance.consentauthorization.infrastructure.account.TrustedChannelAccountOwnershipAdapter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Selects the {@link AccountOwnershipPort} by
 * {@code openfinance.consent.account-ownership.mode}: {@code trusted-channel}
 * (default, interim) or {@code directory} (HTTP, fail closed). Any other value
 * leaves no port, so the service does not start.
 */
@Configuration
public class AccountOwnershipConfiguration {

    static final String MODE = "openfinance.consent.account-ownership.mode";

    @Bean
    @ConditionalOnProperty(name = MODE, havingValue = "trusted-channel", matchIfMissing = true)
    AccountOwnershipPort trustedChannelAccountOwnership() {
        return new TrustedChannelAccountOwnershipAdapter();
    }

    @Bean
    @ConditionalOnProperty(name = MODE, havingValue = "directory")
    AccountOwnershipPort directoryAccountOwnership(
            @Value("${openfinance.consent.account-ownership.directory.base-url:}") String baseUrl,
            @Value("${openfinance.consent.account-ownership.directory.timeout:PT2S}") Duration timeout) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(timeout).build();
        return new DirectoryAccountOwnershipAdapter(http, baseUrl.isBlank() ? null : URI.create(baseUrl), timeout);
    }
}
