package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import java.time.Instant;

/** Remembers DPoP proof ids until they expire so that a proof is accepted once. */
public interface DpopReplayStore {

    /** @return true when the proof id was not seen before (and is now recorded) */
    boolean markUsed(String proofIdHash, Instant expiresAt);

    /** Forgets proof ids that expired before {@code now}. */
    int purgeExpired(Instant now);
}
