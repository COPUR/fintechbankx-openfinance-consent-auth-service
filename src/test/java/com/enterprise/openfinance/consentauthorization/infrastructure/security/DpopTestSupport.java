package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Test identities and RFC 9449 proofs. Access tokens are opaque strings decoded by
 * {@link #jwtDecoder()} into Keycloak-shaped claims:
 * {@code tpp.<clientId>} (DPoP-bound TPP), {@code tppunbound.<clientId>} (no cnf),
 * {@code psu.<customerId>} (first-party channel), {@code svc.<clientId>} (realm role service),
 * {@code wrongaud.<clientId>} (service token for another audience),
 * {@code tpppsu.<clientId>~<customerId>} (DPoP-bound TPP token that also carries the PSU's customer_id),
 * {@code svcdpop.<clientId>} (DPoP-bound token of a client with realm role service).
 */
public final class DpopTestSupport {

    public static final String AUDIENCE = "svc-of-consent-authorization";
    public static final String ISSUER = "https://identity.test/realms/fintechbankx";
    private static final ECKey HOLDER_KEY = generate();
    private static final ECKey OTHER_KEY = generate();

    private DpopTestSupport() {
    }

    public static String thumbprint() {
        try {
            return HOLDER_KEY.computeThumbprint().toString();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String proof(String method, String url, String accessToken) {
        return proof(HOLDER_KEY, method, url, accessToken, Instant.now(), UUID.randomUUID().toString());
    }

    public static String proofWithOtherKey(String method, String url, String accessToken) {
        return proof(OTHER_KEY, method, url, accessToken, Instant.now(), UUID.randomUUID().toString());
    }

    public static String proof(ECKey key, String method, String url, String accessToken, Instant iat, String jti) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                    .type(DpopProofValidator.DPOP_TYPE)
                    .jwk(key.toPublicJWK())
                    .build();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .jwtID(jti)
                    .issueTime(Date.from(iat))
                    .claim("htm", method)
                    .claim("htu", url)
                    .claim("ath", DpopProofValidator.sha256Base64Url(accessToken))
                    .build();
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public static ECKey holderKey() {
        return HOLDER_KEY;
    }

    /** MockMvc: Authorization: DPoP + a fresh proof for the request's method and URL. */
    public static RequestPostProcessor dpop(String accessToken) {
        return request -> {
            request.addHeader("Authorization", "DPoP " + accessToken);
            request.addHeader("DPoP", proof(request.getMethod(), request.getRequestURL().toString(), accessToken));
            request.addHeader("X-FAPI-Interaction-ID", UUID.randomUUID().toString());
            return request;
        };
    }

    /** MockMvc: Authorization: Bearer (no proof), for /api/v1/** callers. */
    public static RequestPostProcessor bearer(String accessToken) {
        return request -> {
            request.addHeader("Authorization", "Bearer " + accessToken);
            request.addHeader("X-FAPI-Interaction-ID", UUID.randomUUID().toString());
            return request;
        };
    }

    public static JwtDecoder jwtDecoder() {
        return token -> {
            int dot = token.indexOf('.');
            if (dot < 0) {
                throw new BadJwtException("unknown test token");
            }
            String kind = token.substring(0, dot);
            String id = token.substring(dot + 1);
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", ISSUER);
            claims.put("aud", List.of(AUDIENCE));
            switch (kind) {
                case "tpp" -> {
                    claims.put("sub", "service-account-" + id);
                    claims.put("azp", id);
                    claims.put("cnf", Map.of("jkt", thumbprint()));
                }
                case "tppunbound" -> {
                    claims.put("sub", "service-account-" + id);
                    claims.put("azp", id);
                }
                case "psu" -> {
                    claims.put("sub", "user-" + id);
                    claims.put("azp", "fintechbankx-web");
                    claims.put("customer_id", id);
                    claims.put("realm_access", Map.of("roles", List.of("customer")));
                }
                case "svc" -> {
                    claims.put("sub", "service-account-" + id);
                    claims.put("azp", id);
                    claims.put("realm_access", Map.of("roles", List.of("service")));
                }
                case "tpppsu" -> {
                    String[] parts = id.split("~", 2);
                    claims.put("sub", "user-" + parts[1]);
                    claims.put("azp", parts[0]);
                    claims.put("customer_id", parts[1]);
                    claims.put("cnf", Map.of("jkt", thumbprint()));
                }
                case "svcdpop" -> {
                    claims.put("sub", "service-account-" + id);
                    claims.put("azp", id);
                    claims.put("cnf", Map.of("jkt", thumbprint()));
                    claims.put("realm_access", Map.of("roles", List.of("service")));
                }
                case "wrongaud" -> {
                    // A service token minted for another resource server.
                    claims.put("aud", List.of("svc-of-some-other-service"));
                    claims.put("sub", "service-account-" + id);
                    claims.put("azp", id);
                    claims.put("realm_access", Map.of("roles", List.of("service")));
                }
                default -> throw new BadJwtException("unknown test token");
            }
            Instant now = Instant.now();
            Jwt jwt = new Jwt(token, now, now.plusSeconds(300), Map.of("alg", "RS256"), claims);
            // Same issuer and audience checks as the Keycloak-backed decoder.
            OAuth2TokenValidatorResult result = ConsentApiSecurityConfiguration.tokenValidator(ISSUER, AUDIENCE).validate(jwt);
            if (result.hasErrors()) {
                throw new JwtValidationException("test token failed validation", result.getErrors());
            }
            return jwt;
        };
    }

    /** Replaces the Keycloak-backed decoder in Spring tests. */
    @TestConfiguration
    public static class TestTokens {
        @Bean
        @Primary
        JwtDecoder testJwtDecoder() {
            return jwtDecoder();
        }
    }

    private static ECKey generate() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
