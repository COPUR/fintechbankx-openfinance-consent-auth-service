package com.enterprise.openfinance.consentauthorization.infrastructure.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Counts operator parks (scripts/ops/outbox-park.sh, outside the app) on
 * outbox.parked.events with exception="OperatorPark", one increment per row.
 *
 * <p>Runs under the relay's advisory lock, so across all replicas and the relay itself
 * exactly one transaction counts a row and marks it park_counted. The relay calls
 * {@link #countWhileLocked()} at the start of each run; a schedule of its own calls
 * {@link #countUnderRelayLock()}, so parks are counted also while the relay is off
 * (before cutover step 5) and the platform alert OutboxEventsParked sees them in time.
 */
public class OperatorParkCounter {

    static final String PARKED_COUNTER = "outbox.parked.events";
    static final String OPERATOR_PARK = "OperatorPark";
    private static final Logger log = LoggerFactory.getLogger(OperatorParkCounter.class);

    private final SpringDataOutboxRepository outbox;
    private final TransactionTemplate transactions;
    private final MeterRegistry meters;

    public OperatorParkCounter(SpringDataOutboxRepository outbox, TransactionTemplate transactions, MeterRegistry meters) {
        this.outbox = outbox;
        this.transactions = transactions;
        this.meters = meters;
    }

    /** Takes the relay lock in a transaction of its own; counts nothing when another replica holds it. */
    public int countUnderRelayLock() {
        Integer counted = transactions.execute(status ->
                outbox.tryRelayLock(OutboxRelay.RELAY_LOCK_KEY) ? countWhileLocked() : 0);
        return counted == null ? 0 : counted;
    }

    /** The caller's transaction holds the relay lock. */
    int countWhileLocked() {
        int counted = 0;
        for (OutboxEventJpaEntity parked : outbox.findUncountedParks()) {
            parked.markParkCounted();
            countParked(meters, OPERATOR_PARK);
            log.warn("Outbox event {} to {} was parked by an operator", parked.getEventId(), parked.getTopic());
            counted++;
        }
        return counted;
    }

    static void countParked(MeterRegistry meters, String exceptionClass) {
        if (meters != null) {
            Counter.builder(PARKED_COUNTER)
                    .description("Outbox rows parked (payload error, or OperatorPark), one increment per row")
                    .tag("service", OutboxRelay.SERVICE_ID)
                    .tag("exception", exceptionClass)
                    .register(meters)
                    .increment();
        }
    }
}
