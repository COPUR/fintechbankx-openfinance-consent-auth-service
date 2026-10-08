package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Single-replica replay store for tests and local runs (openfinance.security.dpop.replay-store=memory). */
public class InMemoryDpopReplayStore implements DpopReplayStore {

    private final Map<String, Instant> seen = new ConcurrentHashMap<>();

    @Override
    public boolean markUsed(String proofIdHash, Instant expiresAt) {
        return seen.putIfAbsent(proofIdHash, expiresAt) == null;
    }

    @Override
    public int purgeExpired(Instant now) {
        int before = seen.size();
        seen.values().removeIf(expiry -> expiry.isBefore(now));
        return before - seen.size();
    }
}
