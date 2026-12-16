package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentApiSecurityConfigurationTest {

    private static final String ISSUER = "https://identity.example.test/realms/fintechbankx";
    private final OAuth2TokenValidator<Jwt> validator =
            ConsentApiSecurityConfiguration.tokenValidator(ISSUER, "svc-of-consent-authorization");

    @Test
    void acceptsTokensForThisServiceFromTheRealm() {
        assertThat(validator.validate(jwt(ISSUER, List.of("account", "svc-of-consent-authorization"))).hasErrors()).isFalse();
    }

    @Test
    void rejectsTokensForAnotherAudienceOrIssuer() {
        assertThat(validator.validate(jwt(ISSUER, List.of("svc-of-retail-data"))).hasErrors()).isTrue();
        assertThat(validator.validate(jwt(ISSUER, null)).hasErrors()).isTrue();
        assertThat(validator.validate(jwt("https://other.example.test/realms/x", List.of("svc-of-consent-authorization"))).hasErrors()).isTrue();
    }

    @Test
    void mapsRealmRolesToUpperCaseRoleAuthorities() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256")
                .claim("realm_access", Map.of("roles", List.of("service", "customer"))).build();

        assertThat(ConsentApiSecurityConfiguration.realmRoles(jwt)).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_SERVICE", "ROLE_CUSTOMER");
        assertThat(ConsentApiSecurityConfiguration.realmRoles(Jwt.withTokenValue("t").header("alg", "RS256").claim("sub", "x").build()))
                .isEmpty();
    }

    @Test
    void decoderIsBuiltWithoutContactingTheIdentityProvider() {
        OidcProperties properties = new OidcProperties(ISSUER, ISSUER + "/protocol/openid-connect/certs", null, null);

        assertThat(new ConsentApiSecurityConfiguration().consentApiJwtDecoder(properties)).isNotNull();
        assertThat(properties.audience()).isEqualTo("svc-of-consent-authorization");
        assertThat(properties.psuIdClaim()).isEqualTo("customer_id");
    }

    private static Jwt jwt(String issuer, List<String> audience) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuer(issuer).subject("s")
                .issuedAt(Instant.now().minusSeconds(5)).expiresAt(Instant.now().plusSeconds(300));
        if (audience != null) {
            builder.audience(audience);
        }
        return builder.build();
    }
}
