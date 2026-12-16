package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * Replay store shared by every replica (table dpop_proof_jti, Flyway V3), so a
 * proof replayed against another pod inside its validity window is rejected too.
 */
public class JdbcDpopReplayStore implements DpopReplayStore {

    private final JdbcTemplate jdbc;

    public JdbcDpopReplayStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean markUsed(String proofIdHash, Instant expiresAt) {
        int inserted = jdbc.update(
                "INSERT INTO dpop_proof_jti (jti_hash, expires_at) VALUES (?, ?) ON CONFLICT (jti_hash) DO NOTHING",
                proofIdHash, Timestamp.from(expiresAt));
        return inserted == 1;
    }

    @Override
    public int purgeExpired(Instant now) {
        return jdbc.update("DELETE FROM dpop_proof_jti WHERE expires_at < ?", Timestamp.from(now));
    }
}
