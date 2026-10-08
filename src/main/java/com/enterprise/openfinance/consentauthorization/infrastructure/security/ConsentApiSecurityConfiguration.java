package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Security for the consent APIs. DPoP applies by path:
 * <ul>
 *   <li>/open-finance/** is TPP-facing: Keycloak token (issuer and aud checked)
 *       presented with the DPoP scheme and a valid proof, whoever the caller is;
 *       tokens with realm role "service" are refused (403), so internal services
 *       cannot bypass the service-callers allow-list of /api/v1;</li>
 *   <li>/api/v1/consents/** is for internal and first-party callers with Bearer:
 *       GET /api/v1/consents/{id} needs realm role "service" and an azp on
 *       openfinance.consent.service-callers; the other /api/v1/consents operations
 *       need an azp on openfinance.consent.first-party-clients.</li>
 * </ul>
 * The OAuth endpoints (/oauth2/**) and the internal JWT lifecycle API keep their
 * own rules in InternalSecurityConfiguration.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({OidcProperties.class, DpopProperties.class, ConsentCallerProperties.class})
public class ConsentApiSecurityConfiguration {

    static final String TPP_PATHS = "/open-finance/**";
    static final String SERVICE_VIEW_PATH = "/api/v1/consents/*";
    static final String FIRST_PARTY_PATHS = "/api/v1/consents/**";

    @Bean
    @Order(1)
    SecurityFilterChain consentApiSecurityFilterChain(HttpSecurity http,
                                                      JwtDecoder jwtDecoder,
                                                      DpopProofValidator dpopProofValidator,
                                                      DpopProperties dpopProperties,
                                                      ConsentCallerProperties callers,
                                                      ObjectMapper objectMapper) throws Exception {
        http.securityMatcher(TPP_PATHS, FIRST_PARTY_PATHS)
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, SERVICE_VIEW_PATH).access(allowListedService(callers))
                        .requestMatchers(FIRST_PARTY_PATHS).access(firstPartyChannel(callers))
                        .requestMatchers(TPP_PATHS).access(notAnInternalService())
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex.accessDeniedHandler(forbidden(objectMapper)))
                .oauth2ResourceServer(oauth -> oauth
                        .bearerTokenResolver(new DpopAwareBearerTokenResolver())
                        .authenticationEntryPoint(unauthorized(objectMapper))
                        .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(realmRoleConverter())));
        if (dpopProperties.enabled()) {
            http.addFilterAfter(new DpopProofFilter(dpopProofValidator, dpopProperties, objectMapper),
                    BearerTokenAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    JwtDecoder consentApiJwtDecoder(OidcProperties oidc) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(oidc.jwkSetUri()).build();
        decoder.setJwtValidator(tokenValidator(oidc.issuerUri(), oidc.audience()));
        return decoder;
    }

    /** Issuer, expiry/not-before (defaults) and aud must contain this service id. */
    static OAuth2TokenValidator<Jwt> tokenValidator(String issuer, String audience) {
        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), audienceValidator);
    }

    /** Keycloak realm roles (lower case) become ROLE_* authorities. */
    static JwtAuthenticationConverter realmRoleConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(ConsentApiSecurityConfiguration::realmRoles);
        return converter;
    }

    static Collection<GrantedAuthority> realmRoles(Jwt jwt) {
        Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
        if (realmAccess == null || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }
        return roles.stream()
                .map(String::valueOf)
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role.toUpperCase(Locale.ROOT)))
                .toList();
    }

    @Bean
    DpopReplayStore dpopReplayStore(DpopProperties properties, ObjectProvider<JdbcTemplate> jdbcTemplate) {
        return "memory".equalsIgnoreCase(properties.replayStore())
                ? new InMemoryDpopReplayStore()
                : new JdbcDpopReplayStore(jdbcTemplate.getObject());
    }

    @Bean
    DpopProofValidator dpopProofValidator(DpopReplayStore replayStore, DpopProperties properties, Clock clock) {
        return new DpopProofValidator(replayStore, clock, properties.proofMaxAge(), properties.clockSkew());
    }

    @Bean
    DpopReplayPurge dpopReplayPurge(DpopReplayStore replayStore, Clock clock) {
        return new DpopReplayPurge(replayStore, clock);
    }

    /** Realm role "service" and azp (or client_id) on openfinance.consent.service-callers. */
    static AuthorizationManager<RequestAuthorizationContext> allowListedService(ConsentCallerProperties callers) {
        return (authentication, context) -> new AuthorizationDecision(
                authentication.get() instanceof JwtAuthenticationToken jwt
                        && hasRole(jwt, "ROLE_SERVICE")
                        && callers.isServiceCaller(clientId(jwt.getToken())));
    }

    /** A first-party channel acting for a customer; never a service account. */
    static AuthorizationManager<RequestAuthorizationContext> firstPartyChannel(ConsentCallerProperties callers) {
        return (authentication, context) -> new AuthorizationDecision(
                authentication.get() instanceof JwtAuthenticationToken jwt
                        && !hasRole(jwt, "ROLE_SERVICE")
                        && callers.isFirstPartyClient(clientId(jwt.getToken())));
    }

    /** TPP API: any authenticated client except internal services (realm role "service"). */
    static AuthorizationManager<RequestAuthorizationContext> notAnInternalService() {
        return (authentication, context) -> new AuthorizationDecision(
                authentication.get() instanceof JwtAuthenticationToken jwt && !hasRole(jwt, "ROLE_SERVICE"));
    }

    private static boolean hasRole(JwtAuthenticationToken jwt, String role) {
        return jwt.getAuthorities().stream().anyMatch(authority -> role.equals(authority.getAuthority()));
    }

    private static String clientId(Jwt jwt) {
        String azp = jwt.getClaimAsString("azp");
        return azp != null && !azp.isBlank() ? azp : jwt.getClaimAsString("client_id");
    }

    static AccessDeniedHandler forbidden(ObjectMapper objectMapper) {
        return (request, response, exception) -> {
            response.setStatus(403);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(), ErrorResponse.of(
                    "FORBIDDEN", "the caller may not use this resource", request.getHeader("X-FAPI-Interaction-ID")));
        };
    }

    static AuthenticationEntryPoint unauthorized(ObjectMapper objectMapper) {
        return (request, response, exception) -> {
            response.setStatus(401);
            response.setHeader("WWW-Authenticate", "DPoP algs=\"ES256 PS256 RS256\", error=\"invalid_token\"");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(), ErrorResponse.of(
                    "UNAUTHORIZED", "a valid access token is required", request.getHeader("X-FAPI-Interaction-ID")));
        };
    }

    static class DpopReplayPurge {
        private final DpopReplayStore store;
        private final Clock clock;

        DpopReplayPurge(DpopReplayStore store, Clock clock) {
            this.store = store;
            this.clock = clock;
        }

        @Scheduled(fixedDelayString = "${openfinance.security.dpop.purge-interval:PT5M}")
        void purge() {
            store.purgeExpired(clock.instant());
        }
    }
}
