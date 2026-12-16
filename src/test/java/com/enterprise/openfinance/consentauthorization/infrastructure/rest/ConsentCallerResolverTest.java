package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.ConsentCallerProperties;
import com.enterprise.openfinance.consentauthorization.infrastructure.security.OidcProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsentCallerResolverTest {

    private final ConsentCallerResolver resolver =
            new ConsentCallerResolver(new OidcProperties("iss", "jwks", "svc-of-consent-authorization", "customer_id"),
                    new ConsentCallerProperties(null, null));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void tppTokenYieldsTheClientId() {
        authenticate(Jwt.withTokenValue("t").header("alg", "RS256").claim("azp", "TPP-1").build(), List.of());

        assertThat(resolver.currentParty()).isEqualTo(ConsentParty.thirdParty("TPP-1"));
    }

    @Test
    void customerTokenYieldsTheCustomerIdFromTheConfiguredClaim() {
        authenticate(Jwt.withTokenValue("t").header("alg", "RS256")
                .claim("client_id", "fintechbankx-web").claim("customer_id", "CUST-1").build(), List.of());

        assertThat(resolver.currentParty()).isEqualTo(ConsentParty.customer("fintechbankx-web", "CUST-1"));
    }

    @Test
    void tppTokenCarryingACustomerIdIsStillATpp() {
        authenticate(Jwt.withTokenValue("t").header("alg", "RS256")
                .claim("azp", "TPP-1").claim("customer_id", "CUST-1").build(), List.of());

        ConsentParty party = resolver.currentParty();
        assertThat(party.kind()).isEqualTo(ConsentParty.Kind.THIRD_PARTY);
        assertThat(party).isEqualTo(ConsentParty.thirdPartyForCustomer("TPP-1", "CUST-1"));
    }

    @Test
    void firstPartyTokenWithoutACustomerIdIsRejected() {
        authenticate(Jwt.withTokenValue("t").header("alg", "RS256").claim("azp", "fintechbankx-mobile").build(), List.of());

        assertThatThrownBy(resolver::currentParty).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void serviceRoleYieldsAnInternalService() {
        authenticate(Jwt.withTokenValue("t").header("alg", "RS256").subject("svc-x").build(), List.of("ROLE_SERVICE"));

        assertThat(resolver.currentParty().internalService()).isTrue();
    }

    @Test
    void rejectsMissingOrAnonymousCallers() {
        assertThatThrownBy(resolver::currentParty).isInstanceOf(AuthenticationCredentialsNotFoundException.class);

        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("u", "p"));
        assertThatThrownBy(resolver::currentParty).isInstanceOf(AuthenticationCredentialsNotFoundException.class);

        authenticate(Jwt.withTokenValue("t").header("alg", "RS256").subject("nobody").build(), List.of());
        assertThatThrownBy(resolver::currentParty).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    private static void authenticate(Jwt jwt, List<String> authorities) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                jwt, authorities.stream().map(SimpleGrantedAuthority::new).toList()));
    }
}
