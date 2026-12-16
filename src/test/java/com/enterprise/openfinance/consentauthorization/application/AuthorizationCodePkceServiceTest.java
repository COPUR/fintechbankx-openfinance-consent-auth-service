package com.enterprise.openfinance.consentauthorization.application;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeWithPkceCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.ExchangeAuthorizationCodeCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.AuthorizationCodeGrant;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AuthorizationCodeStore;
import com.enterprise.openfinance.consentauthorization.domain.exception.OAuthProtocolException;
import org.junit.jupiter.api.Tag;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("unit")
class AuthorizationCodePkceServiceTest {

    private static final Instant NOW = Instant.parse("2026-02-11T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void redirectEncodesStateAndKeepsTheClientsQuery() {
        ConsentManagementUseCase consentUseCase = Mockito.mock(ConsentManagementUseCase.class);
        Mockito.when(consentUseCase.getConsent(Mockito.anyString())).thenReturn(Optional.of(consentIssuedTo("client-app")));
        Mockito.when(consentUseCase.hasActiveConsentForScopes(Mockito.eq("CONSENT-100"), Mockito.any(Set.class)))
                .thenReturn(true);
        PkceService pkceService = new PkceService(payload -> {
            try {
                return java.security.MessageDigest.getInstance("SHA-256").digest(payload);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }, new SecureRandom());
        AuthorizationCodePkceService service = new AuthorizationCodePkceService(consentUseCase,
                new InMemoryAuthorizationCodeStoreStub(), pkceService, PkceTokenPolicy.defaults(), CLOCK, new SecureRandom());
        String challenge = pkceService.deriveS256CodeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");

        var redirect = service.authorize(new AuthorizeWithPkceCommand("code", "client-app",
                "https://tpp.example/callback?tenant=a1", "ReadAccounts", "x y&code=forged", "CONSENT-100",
                challenge, "S256"));

        assertThat(redirect.redirectUri()).isEqualTo("https://tpp.example/callback?tenant=a1&code=" + redirect.code()
                + "&state=x%20y%26code%3Dforged");
    }

    @Test
    void shouldIssueAndExchangeAuthorizationCode() {
        ConsentManagementUseCase consentUseCase = Mockito.mock(ConsentManagementUseCase.class);
        Mockito.when(consentUseCase.getConsent(Mockito.anyString())).thenReturn(Optional.of(consentIssuedTo("client-app")));
        Mockito.when(consentUseCase.hasActiveConsentForScopes(
                Mockito.eq("CONSENT-100"),
                Mockito.any(Set.class)
        )).thenReturn(true);

        InMemoryAuthorizationCodeStoreStub store = new InMemoryAuthorizationCodeStoreStub();
        PkceService pkceService = new PkceService(payload -> {
            try {
                return java.security.MessageDigest.getInstance("SHA-256").digest(payload);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }, new SecureRandom());
        PkceTokenPolicy properties = PkceTokenPolicy.defaults();

        AuthorizationCodePkceService service = new AuthorizationCodePkceService(
                consentUseCase,
                store,
                pkceService,
                properties,
                CLOCK,
                new SecureRandom()
        );

        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String challenge = pkceService.deriveS256CodeChallenge(verifier);

        var redirect = service.authorize(new AuthorizeWithPkceCommand(
                "code",
                "client-app",
                "https://tpp.example/callback",
                "ReadAccounts ReadBalances",
                "state-1",
                "CONSENT-100",
                challenge,
                "S256"
        ));

        assertThat(redirect.redirectUri()).contains("code=");
        assertThat(redirect.redirectUri()).contains("state=state-1");
        assertThat(store.findByCode(redirect.code())).isPresent();

        var token = service.exchange(new ExchangeAuthorizationCodeCommand(
                "authorization_code",
                redirect.code(),
                verifier,
                "client-app",
                "https://tpp.example/callback"
        ));

        assertThat(token.tokenType()).isEqualTo("Bearer");
        assertThat(token.accessToken()).isNotBlank();
        assertThat(token.refreshToken()).isNotBlank();
    }

    @Test
    void shouldRejectAuthorizationWhenConsentIsNotActive() {
        ConsentManagementUseCase consentUseCase = Mockito.mock(ConsentManagementUseCase.class);
        Mockito.when(consentUseCase.getConsent(Mockito.anyString())).thenReturn(Optional.of(consentIssuedTo("client-app")));
        Mockito.when(consentUseCase.hasActiveConsentForScopes(Mockito.anyString(), Mockito.any(Set.class)))
                .thenReturn(false);

        AuthorizationCodePkceService service = new AuthorizationCodePkceService(
                consentUseCase,
                new InMemoryAuthorizationCodeStoreStub(),
                new PkceService(payload -> payload, new SecureRandom()),
                PkceTokenPolicy.defaults(),
                CLOCK,
                new SecureRandom()
        );

        assertThatThrownBy(() -> service.authorize(new AuthorizeWithPkceCommand(
                "code",
                "client-app",
                "https://tpp.example/callback",
                "ReadAccounts",
                null,
                "CONSENT-200",
                "challenge",
                "S256"
        )))
                .isInstanceOf(OAuthProtocolException.class)
                .hasMessageContaining("consent is not active");
    }

    @Test
    void shouldRejectCodeReplay() {
        ConsentManagementUseCase consentUseCase = Mockito.mock(ConsentManagementUseCase.class);
        Mockito.when(consentUseCase.getConsent(Mockito.anyString())).thenReturn(Optional.of(consentIssuedTo("client-app")));
        Mockito.when(consentUseCase.hasActiveConsentForScopes(Mockito.anyString(), Mockito.any(Set.class)))
                .thenReturn(true);

        PkceService pkceService = new PkceService(payload -> {
            try {
                return java.security.MessageDigest.getInstance("SHA-256").digest(payload);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }, new SecureRandom());

        AuthorizationCodePkceService service = new AuthorizationCodePkceService(
                consentUseCase,
                new InMemoryAuthorizationCodeStoreStub(),
                pkceService,
                PkceTokenPolicy.defaults(),
                CLOCK,
                new SecureRandom()
        );

        String verifier = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~";
        String challenge = pkceService.deriveS256CodeChallenge(verifier);
        String code = service.authorize(new AuthorizeWithPkceCommand(
                "code",
                "client-app",
                "https://tpp.example/callback",
                "ReadAccounts",
                null,
                "CONSENT-300",
                challenge,
                "S256"
        )).code();

        service.exchange(new ExchangeAuthorizationCodeCommand(
                "authorization_code",
                code,
                verifier,
                "client-app",
                "https://tpp.example/callback"
        ));

        assertThatThrownBy(() -> service.exchange(new ExchangeAuthorizationCodeCommand(
                "authorization_code",
                code,
                verifier,
                "client-app",
                "https://tpp.example/callback"
        )))
                .isInstanceOf(OAuthProtocolException.class)
                .hasMessageContaining("already been consumed");
    }

    @Test
    void shouldDenyAuthorizationCodeToAClientThatDidNotRequestTheConsent() {
        ConsentManagementUseCase consentUseCase = Mockito.mock(ConsentManagementUseCase.class);
        Mockito.when(consentUseCase.getConsent("CONSENT-100")).thenReturn(Optional.of(consentIssuedTo("other-tpp")));
        Mockito.when(consentUseCase.hasActiveConsentForScopes(Mockito.anyString(), Mockito.any(Set.class))).thenReturn(true);
        InMemoryAuthorizationCodeStoreStub store = new InMemoryAuthorizationCodeStoreStub();
        PkceService pkceService = new PkceService(payload -> payload, new SecureRandom());
        AuthorizationCodePkceService service = new AuthorizationCodePkceService(
                consentUseCase, store, pkceService, PkceTokenPolicy.defaults(), CLOCK, new SecureRandom());

        assertThatThrownBy(() -> service.authorize(new AuthorizeWithPkceCommand(
                "code", "client-app", "https://tpp.example/callback", "ReadAccounts", "state",
                "CONSENT-100", "challenge", "S256")))
                .isInstanceOf(OAuthProtocolException.class)
                .hasMessageContaining("consent is not active");
        assertThat(store.findByCode("any")).isEmpty();
    }

    private static Consent consentIssuedTo(String participantId) {
        return Consent.restore("CONSENT-100", "CUST-100", participantId, Set.of("READACCOUNTS", "READBALANCES"), Set.of(),
                Set.of(), "PFM", NOW.minusSeconds(60), NOW.plusSeconds(3600), ConsentStatus.AUTHORIZED,
                NOW.minusSeconds(30), null, null, 1L);
    }

    private static final class InMemoryAuthorizationCodeStoreStub implements AuthorizationCodeStore {
        private final Map<String, AuthorizationCodeGrant> store = new ConcurrentHashMap<>();

        @Override
        public AuthorizationCodeGrant save(AuthorizationCodeGrant grant) {
            store.put(grant.getCode(), grant);
            return grant;
        }

        @Override
        public Optional<AuthorizationCodeGrant> findByCode(String code) {
            return Optional.ofNullable(store.get(code));
        }

        @Override
        public Optional<AuthorizationCodeGrant> findByCodeForUpdate(String code) {
            return findByCode(code);
        }
    }
}
