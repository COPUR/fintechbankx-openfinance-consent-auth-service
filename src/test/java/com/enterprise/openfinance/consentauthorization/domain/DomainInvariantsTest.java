package com.enterprise.openfinance.consentauthorization.domain;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeWithPkceCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.ExchangeAuthorizationCodeCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.AuthorizationCodeGrant;
import com.enterprise.openfinance.consentauthorization.domain.model.AuthorizationRedirect;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentStatus;
import com.enterprise.openfinance.consentauthorization.domain.model.TokenResult;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.command.InternalAuthenticateCommand;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.exception.InternalAuthenticationException;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalSystemSecretRecord;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenIssueResult;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenPrincipal;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.model.InternalTokenSession;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every guard clause of the consent and internal-token value objects, with the message a caller sees. */
class DomainInvariantsTest {

    private static final Instant T0 = Instant.parse("2026-02-11T12:00:00Z");
    private static final Instant T1 = T0.plusSeconds(300);

    @Test
    void authorizationCodeGrantRequiresEveryField() {
        rejects(() -> grant(" ", "c", "r", "s", "k", "h", "S256", T0, T1), "code is required");
        rejects(() -> grant("x", " ", "r", "s", "k", "h", "S256", T0, T1), "clientId is required");
        rejects(() -> grant("x", "c", " ", "s", "k", "h", "S256", T0, T1), "redirectUri is required");
        rejects(() -> grant("x", "c", "r", " ", "k", "h", "S256", T0, T1), "scope is required");
        rejects(() -> grant("x", "c", "r", "s", " ", "h", "S256", T0, T1), "consentId is required");
        rejects(() -> grant("x", "c", "r", "s", "k", " ", "S256", T0, T1), "codeChallenge is required");
        rejects(() -> grant("x", "c", "r", "s", "k", "h", " ", T0, T1), "codeChallengeMethod is required");
        rejects(() -> grant("x", "c", "r", "s", "k", "h", "S256", null, T1), "issuedAt is required");
        rejects(() -> grant("x", "c", "r", "s", "k", "h", "S256", T0, T0), "expiresAt must be after issuedAt");
    }

    @Test
    void restoredGrantKeepsConsumptionAndRejectsAConsumedCodeWithoutTimestamp() {
        AuthorizationCodeGrant restored = AuthorizationCodeGrant.restore(
                "code-1", "TPP-1", "https://tpp/cb", "ReadAccounts", "CONSENT-1", "challenge", "S256",
                T0, T1, true, T0.plusSeconds(10));

        assertThat(restored.isConsumed()).isTrue();
        assertThat(restored.getConsumedAt()).isEqualTo(T0.plusSeconds(10));
        assertThat(restored.getClientId()).isEqualTo("TPP-1");
        assertThat(restored.getRedirectUri()).isEqualTo("https://tpp/cb");
        assertThat(restored.getConsentId()).isEqualTo("CONSENT-1");
        assertThat(restored.getCodeChallengeMethod()).isEqualTo("S256");
        assertThat(restored.getIssuedAt()).isEqualTo(T0);
        assertThat(restored.getExpiresAt()).isEqualTo(T1);
        rejects(() -> AuthorizationCodeGrant.restore("code-1", "TPP-1", "https://tpp/cb", "ReadAccounts", "CONSENT-1",
                "challenge", "S256", T0, T1, true, null), "consumedAt is required for a consumed code");
    }

    @Test
    void expiredCodeCannotBeConsumed() {
        AuthorizationCodeGrant grant = grant("x", "c", "r", "s", "k", "h", "S256", T0, T1);

        assertThatThrownBy(() -> grant.consume(T1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("authorization code expired");
        assertThat(grant.isConsumed()).isFalse();
    }

    @Test
    void oauthResultsRequireTheirFields() {
        rejects(() -> new AuthorizationRedirect(" ", "s", "https://tpp/cb", T1), "code is required");
        rejects(() -> new AuthorizationRedirect("c", "s", "https://tpp/cb", null), "expiresAt is required");
        rejects(() -> new TokenResult(" ", "Bearer", 900, "r", "s"), "accessToken is required");
        rejects(() -> new TokenResult("a", " ", 900, "r", "s"), "tokenType is required");
        rejects(() -> new TokenResult("a", "Bearer", 900, " ", "s"), "refreshToken is required");
        rejects(() -> new TokenResult("a", "Bearer", 900, "r", " "), "scope is required");
    }

    @Test
    void oauthCommandsRequireTheirParameters() {
        rejects(() -> new ExchangeAuthorizationCodeCommand("authorization_code", " ", "v", "c", "r"), "code is required");
        rejects(() -> new ExchangeAuthorizationCodeCommand("authorization_code", "x", " ", "c", "r"), "code_verifier is required");
        rejects(() -> new ExchangeAuthorizationCodeCommand("authorization_code", "x", "v", " ", "r"), "client_id is required");
        rejects(() -> new ExchangeAuthorizationCodeCommand("authorization_code", "x", "v", "c", " "), "redirect_uri is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", " ", "r", "s", "st", "k", "h", "S256"), "client_id is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", "c", " ", "s", "st", "k", "h", "S256"), "redirect_uri is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", "c", "r", " ", "st", "k", "h", "S256"), "scope is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", "c", "r", "s", "st", " ", "h", "S256"), "consent_id is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", "c", "r", "s", "st", "k", " ", "S256"), "code_challenge is required");
        rejects(() -> new AuthorizeWithPkceCommand("code", "c", "r", "s", "st", "k", "h", " "), "code_challenge_method is required");
    }

    @Test
    void internalTokenValuesRequireTheirFields() {
        rejects(() -> new InternalAuthenticateCommand(" ", "p"), "username is required");
        rejects(() -> new InternalAuthenticateCommand("u", null), "password is required");
        rejects(() -> new InternalTokenPrincipal(" ", "j", T0, T1), "subject is required");
        rejects(() -> new InternalTokenPrincipal("s", " ", T0, T1), "jti is required");
        rejects(() -> new InternalTokenPrincipal("s", "j", null, T1), "issuedAt and expiresAt are required");
        rejects(() -> new InternalTokenPrincipal("s", "j", T1, T0), "expiresAt must be after issuedAt");
        rejects(() -> new InternalTokenIssueResult(" ", "Bearer", 900, "j", T0, T1), "accessToken is required");
        rejects(() -> new InternalTokenIssueResult("a", " ", 900, "j", T0, T1), "tokenType is required");
        rejects(() -> new InternalTokenIssueResult("a", "Bearer", 0, "j", T0, T1), "expiresInSeconds must be greater than zero");
        rejects(() -> new InternalTokenIssueResult("a", "Bearer", 900, " ", T0, T1), "jti is required");
        rejects(() -> new InternalTokenIssueResult("a", "Bearer", 900, "j", null, T1), "issuedAt and expiresAt are required");
        rejects(() -> new InternalTokenIssueResult("a", "Bearer", 900, "j", T1, T0), "expiresAt must be after issuedAt");
        rejects(() -> InternalTokenSession.active("j", "s", null, T1), "issuedAt and expiresAt are required");
        assertThat(InternalTokenSession.restore("j", "s", T0, T1, false, T0.plusSeconds(1)).isActiveFlag()).isFalse();
        assertThat(new InternalAuthenticationException("locked", true).isThrottled()).isTrue();
    }

    @Test
    void secretMetadataRequiresEveryField() {
        rejects(() -> secret("k", " ", "h", "s", "c", T0, T0), "Masked value is required");
        rejects(() -> secret("k", "m", " ", "s", "c", T0, T0), "Secret hash is required");
        rejects(() -> secret("k", "m", "h", " ", "c", T0, T0), "Hash salt is required");
        rejects(() -> secret("k", "m", "h", "s", " ", T0, T0), "Classification is required");
        rejects(() -> secret("k", "m", "h", "s", "c", null, T0), "Timestamps are required");
    }

    @Test
    void consentRestoreAcceptsMissingAccountsAndScopeNormalisationRejectsPunctuationOnly() {
        Consent restored = Consent.restore("CONSENT-1", "C", "P", Set.of("READACCOUNTS"), Set.of(), null, "PFM",
                T0, T1, ConsentStatus.PENDING, null, null, null, 0L);
        assertThat(restored.getAccountIds()).isEmpty();
        rejects(() -> restored.coversScopes(Set.of("--")), "scope cannot be blank");
    }

    private static AuthorizationCodeGrant grant(String code, String clientId, String redirectUri, String scope,
                                                String consentId, String challenge, String method,
                                                Instant issuedAt, Instant expiresAt) {
        return new AuthorizationCodeGrant(code, clientId, redirectUri, scope, consentId, challenge, method, issuedAt, expiresAt);
    }

    private static InternalSystemSecretRecord secret(String key, String masked, String hash, String salt, String classification,
                                                     Instant createdAt, Instant updatedAt) {
        return new InternalSystemSecretRecord(key, masked, hash, salt, classification, 1L, createdAt, updatedAt);
    }

    private static void rejects(ThrowingCallable call, String message) {
        assertThatThrownBy(call).isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }
}
