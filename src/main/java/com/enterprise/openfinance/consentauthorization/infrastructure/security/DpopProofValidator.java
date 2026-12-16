package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Validates a DPoP proof (RFC 9449 section 4.3) for one request: typ dpop+jwt,
 * asymmetric signature by the embedded public JWK, htm/htu matching the request,
 * fresh iat, ath = SHA-256 of the access token, a single-use jti, and the JWK
 * thumbprint equal to the token's cnf.jkt.
 */
public class DpopProofValidator {

    static final JOSEObjectType DPOP_TYPE = new JOSEObjectType("dpop+jwt");

    private final DpopReplayStore replayStore;
    private final Clock clock;
    private final Duration maxAge;
    private final Duration clockSkew;

    public DpopProofValidator(DpopReplayStore replayStore, Clock clock, Duration maxAge, Duration clockSkew) {
        this.replayStore = replayStore;
        this.clock = clock;
        this.maxAge = maxAge;
        this.clockSkew = clockSkew;
    }

    public void validate(String proof, String httpMethod, String requestUri, String accessToken, String expectedJkt) {
        SignedJWT jwt = parse(proof);
        JWSHeader header = jwt.getHeader();
        if (!DPOP_TYPE.equals(header.getType())) {
            throw new DpopValidationException("DPoP proof typ must be dpop+jwt");
        }
        JWSAlgorithm alg = header.getAlgorithm();
        if (!JWSAlgorithm.Family.SIGNATURE.contains(alg) || JWSAlgorithm.Family.HMAC_SHA.contains(alg)) {
            throw new DpopValidationException("DPoP proof must use an asymmetric signature algorithm");
        }
        JWK jwk = header.getJWK();
        if (jwk == null || jwk.isPrivate()) {
            throw new DpopValidationException("DPoP proof must carry a public jwk header");
        }
        verifySignature(jwt, header, jwk);

        JWTClaimsSet claims = claims(jwt);
        if (!httpMethod.equals(claims.getClaim("htm"))) {
            throw new DpopValidationException("DPoP proof htm does not match the request method");
        }
        Object htu = claims.getClaim("htu");
        String expected = normalize(requestUri);
        if (!(htu instanceof String htuValue) || expected == null || !expected.equals(normalize(htuValue))) {
            throw new DpopValidationException("DPoP proof htu does not match the request URI");
        }
        Instant issuedAt = issuedAt(claims);
        Instant now = clock.instant();
        if (issuedAt.isAfter(now.plus(clockSkew)) || issuedAt.isBefore(now.minus(maxAge).minus(clockSkew))) {
            throw new DpopValidationException("DPoP proof iat is outside the accepted window");
        }
        if (!sha256Base64Url(accessToken).equals(claims.getClaim("ath"))) {
            throw new DpopValidationException("DPoP proof ath does not match the access token");
        }
        String thumbprint = thumbprint(jwk);
        if (expectedJkt == null || !expectedJkt.equals(thumbprint)) {
            throw new DpopValidationException("DPoP proof key does not match the access token cnf.jkt");
        }
        String jti = claims.getJWTID();
        if (jti == null || jti.isBlank()) {
            throw new DpopValidationException("DPoP proof jti is required");
        }
        String proofIdHash = HexFormat.of().formatHex(sha256(thumbprint + ':' + jti));
        if (!replayStore.markUsed(proofIdHash, issuedAt.plus(maxAge).plus(clockSkew))) {
            throw new DpopValidationException("DPoP proof has already been used");
        }
    }

    private static SignedJWT parse(String proof) {
        try {
            return SignedJWT.parse(proof);
        } catch (ParseException | RuntimeException e) {
            throw new DpopValidationException("DPoP proof is not a signed JWT");
        }
    }

    private static JWTClaimsSet claims(SignedJWT jwt) {
        try {
            return jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new DpopValidationException("DPoP proof claims are malformed");
        }
    }

    private static Instant issuedAt(JWTClaimsSet claims) {
        Date iat = claims.getIssueTime();
        if (iat == null) {
            throw new DpopValidationException("DPoP proof iat is required");
        }
        return iat.toInstant();
    }

    private static void verifySignature(SignedJWT jwt, JWSHeader header, JWK jwk) {
        try {
            Key key = switch (jwk) {
                case ECKey ec -> ec.toECPublicKey();
                case RSAKey rsa -> rsa.toRSAPublicKey();
                default -> throw new DpopValidationException("DPoP proof key type is not supported");
            };
            JWSVerifier verifier = new DefaultJWSVerifierFactory().createJWSVerifier(header, key);
            if (!jwt.verify(verifier)) {
                throw new DpopValidationException("DPoP proof signature is invalid");
            }
        } catch (JOSEException e) {
            throw new DpopValidationException("DPoP proof signature cannot be verified");
        }
    }

    private static String thumbprint(JWK jwk) {
        try {
            return jwk.computeThumbprint().toString();
        } catch (JOSEException e) {
            throw new DpopValidationException("DPoP proof key thumbprint cannot be computed");
        }
    }

    /** Scheme and host lower-cased, default port dropped, query and fragment ignored (RFC 9449 section 4.3). */
    /**
     * RFC 9449 section 4.3: htu and the request URI compare after RFC 3986 syntax-based
     * normalisation (section 6.2.2) and scheme-based normalisation (section 6.2.3),
     * without query and fragment. Scheme and host are lower-cased, the default port is
     * dropped, an empty path is "/", percent-encoded unreserved characters are decoded
     * and the hex digits of every other percent-encoding are upper-cased (so %2F stays
     * distinct from "/"). Dot segments are not removed: the Spring Security firewall
     * already refuses such request paths. Returns null for a malformed URI, which then
     * matches nothing.
     */
    static String normalize(String uri) {
        try {
            URI parsed = URI.create(uri.trim());
            String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
            String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
            int port = parsed.getPort();
            boolean defaultPort = port == -1 || ("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80);
            String path = parsed.getRawPath() == null || parsed.getRawPath().isEmpty() ? "/" : parsed.getRawPath();
            return scheme + "://" + host + (defaultPort ? "" : ":" + port) + normalizePercentEncoding(path);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Decodes percent-encoded unreserved characters; upper-cases the hex of the others. */
    static String normalizePercentEncoding(String rawPath) {
        StringBuilder out = new StringBuilder(rawPath.length());
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c != '%') {
                out.append(c);
                continue;
            }
            if (i + 2 >= rawPath.length()) {
                throw new IllegalArgumentException("truncated percent-encoding");
            }
            String hex = rawPath.substring(i + 1, i + 3);
            char decoded = (char) Integer.parseInt(hex, 16);
            if (isUnreserved(decoded)) {
                out.append(decoded);
            } else {
                out.append('%').append(hex.toUpperCase(Locale.ROOT));
            }
            i += 2;
        }
        return out.toString();
    }

    private static boolean isUnreserved(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '-' || c == '.' || c == '_' || c == '~';
    }

    static String sha256Base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(value));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
