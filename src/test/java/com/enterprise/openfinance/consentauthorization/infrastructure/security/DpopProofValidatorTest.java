package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DpopProofValidatorTest {

    private static final Instant NOW = Instant.parse("2026-10-08T10:00:00Z");
    private static final String URL = "https://api.example.test/open-finance/v1/consents";
    private static final String TOKEN = "tpp.TPP-1";

    private final InMemoryDpopReplayStore replayStore = new InMemoryDpopReplayStore();
    private final DpopProofValidator validator = new DpopProofValidator(
            replayStore, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(60), Duration.ofSeconds(5));

    @Test
    void acceptsAFreshProofOnceAndRejectsItsReplay() {
        String proof = proof("POST", URL, TOKEN, NOW, "jti-1");

        assertThatCode(() -> validator.validate(proof, "POST", URL + "?ignored=query", TOKEN, DpopTestSupport.thumbprint()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(proof, "POST", URL, TOKEN, DpopTestSupport.thumbprint()))
                .hasMessageContaining("already been used");
    }

    @Test
    void rejectsMethodUriTokenAndKeyMismatches() {
        String jkt = DpopTestSupport.thumbprint();
        assertThatThrownBy(() -> validator.validate(proof("GET", URL, TOKEN, NOW, "a"), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("htm");
        assertThatThrownBy(() -> validator.validate(proof("POST", "https://evil.test/open-finance/v1/consents", TOKEN, NOW, "b"), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("htu");
        assertThatThrownBy(() -> validator.validate(proof("POST", URL, "other-token", NOW, "c"), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("ath");
        assertThatThrownBy(() -> validator.validate(proof("POST", URL, TOKEN, NOW, "d"), "POST", URL, TOKEN, "not-the-key"))
                .hasMessageContaining("cnf.jkt");
        assertThat(replayStore.markUsed("unused", NOW)).isTrue();
    }

    @Test
    void rejectsStaleAndFutureProofs() {
        String jkt = DpopTestSupport.thumbprint();
        assertThatThrownBy(() -> validator.validate(proof("POST", URL, TOKEN, NOW.minusSeconds(66), "e"), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("iat");
        assertThatThrownBy(() -> validator.validate(proof("POST", URL, TOKEN, NOW.plusSeconds(6), "f"), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("iat");
        assertThatCode(() -> validator.validate(proof("POST", URL, TOKEN, NOW.minusSeconds(64), "g"), "POST", URL, TOKEN, jkt))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMalformedSymmetricAndUntypedProofs() throws Exception {
        String jkt = DpopTestSupport.thumbprint();
        assertThatThrownBy(() -> validator.validate("not-a-jwt", "POST", URL, TOKEN, jkt))
                .hasMessageContaining("not a signed JWT");

        SignedJWT hmac = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(DpopProofValidator.DPOP_TYPE).build(),
                new JWTClaimsSet.Builder().jwtID("h").issueTime(Date.from(NOW)).build());
        hmac.sign(new MACSigner("0123456789abcdef0123456789abcdef"));
        assertThatThrownBy(() -> validator.validate(hmac.serialize(), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("asymmetric");

        SignedJWT untyped = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).build(),
                new JWTClaimsSet.Builder().jwtID("u").build());
        untyped.sign(new MACSigner("0123456789abcdef0123456789abcdef"));
        assertThatThrownBy(() -> validator.validate(untyped.serialize(), "POST", URL, TOKEN, jkt))
                .hasMessageContaining("typ");
    }

    @Test
    void normalisesSchemeHostDefaultPortAndQuery() {
        assertThat(DpopProofValidator.normalize("HTTPS://API.Example.test:443/a/b?x=1#f"))
                .isEqualTo("https://api.example.test/a/b");
        assertThat(DpopProofValidator.normalize("http://localhost:8080/a")).isEqualTo("http://localhost:8080/a");
        assertThat(DpopProofValidator.normalize("http://localhost")).isEqualTo("http://localhost/");
    }

    @Test
    void decodesUnreservedPercentEncodingsAndKeepsReservedOnesEncoded() {
        // RFC 9449 section 4.3 with RFC 3986 section 6.2.2: percent-encoded unreserved
        // characters equal their literal form; hex digits compare case-insensitively.
        assertThat(DpopProofValidator.normalize("https://api.example.test/open-finance/v1/consent%73/c%2D1%7e%5F?q=%73#f"))
                .isEqualTo("https://api.example.test/open-finance/v1/consents/c-1~_");
        assertThat(DpopProofValidator.normalize("https://api.example.test/a%2fb%c3%a9"))
                .isEqualTo("https://api.example.test/a%2Fb%C3%A9");
        assertThat(DpopProofValidator.normalize("https://api.example.test/a%2Fb"))
                .isNotEqualTo(DpopProofValidator.normalize("https://api.example.test/a/b"));
    }

    @Test
    void acceptsAProofWhoseHtuEncodesUnreservedCharactersOfTheRequestPath() {
        String jkt = DpopTestSupport.thumbprint();
        assertThatCode(() -> validator.validate(proof("POST", URL.replace("consents", "consent%73"), TOKEN, NOW, "n1"),
                "POST", URL, TOKEN, jkt)).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(proof("POST", URL, TOKEN, NOW, "n2"),
                "POST", URL.replace("consents", "c%6Fnsents"), TOKEN, jkt)).doesNotThrowAnyException();
    }

    @Test
    void malformedUrisNeverMatchEachOther() {
        String jkt = DpopTestSupport.thumbprint();
        String malformed = "https://api.example.test/open-finance/v1/consents/%zz";
        assertThatThrownBy(() -> validator.validate(proof("POST", malformed, TOKEN, NOW, "m1"), "POST", malformed, TOKEN, jkt))
                .hasMessageContaining("htu");
    }

    @Test
    void inMemoryReplayStoreForgetsExpiredProofs() {
        replayStore.markUsed("old", NOW.minusSeconds(1));
        replayStore.markUsed("new", NOW.plusSeconds(60));

        assertThat(replayStore.purgeExpired(NOW)).isEqualTo(1);
        assertThat(replayStore.markUsed("old", NOW.plusSeconds(60))).isTrue();
        assertThat(replayStore.markUsed("new", NOW.plusSeconds(60))).isFalse();
    }

    private static String proof(String method, String url, String token, Instant iat, String jti) {
        return DpopTestSupport.proof(DpopTestSupport.holderKey(), method, url, token, iat, jti);
    }
}
