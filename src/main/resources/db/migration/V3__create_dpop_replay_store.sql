-- Single-use DPoP proofs (RFC 9449 jti) shared by every replica. Rows live for
-- the proof validity window and are purged by the service on a schedule.
CREATE TABLE dpop_proof_jti (
    jti_hash   VARCHAR(64) PRIMARY KEY,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_dpop_proof_jti_expires_at ON dpop_proof_jti (expires_at);
