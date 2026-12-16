package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.application.ConsentQueryBudget;
import com.enterprise.openfinance.consentauthorization.application.PkceTokenPolicy;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.SoftHsmProperties;
import com.enterprise.openfinance.consentauthorization.infrastructure.jwtlifecycle.config.InternalSecurityProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;
import java.time.Clock;

@Configuration
@EnableConfigurationProperties({OAuth2PkceProperties.class, SoftHsmProperties.class, InternalSecurityProperties.class, ConsentQueryBudgetProperties.class})
public class ConsentConfiguration {

    @Bean
    public Clock consentClock() {
        return Clock.systemUTC();
    }

    @Bean
    public PkceTokenPolicy pkceTokenPolicy(OAuth2PkceProperties properties) {
        return new PkceTokenPolicy(
                properties.getAuthorizationCodeTtl(), properties.getAccessTokenTtl(), properties.getRefreshTokenTtl());
    }

    @Bean
    public ConsentQueryBudget consentQueryBudget(ConsentQueryBudgetProperties properties) {
        return properties.toBudget();
    }

    @Bean
    public SecureRandom secureRandom() {
        return new SecureRandom();
    }
}
