package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentExpiryUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Scheduled consent expiry sweep (on by default; openfinance.consent.expiry-sweep.*).
 * Every replica runs it; FOR UPDATE SKIP LOCKED in the store lets them share the work
 * without taking the same consent twice. Each page is its own transaction.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "openfinance.consent.expiry-sweep", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ConsentExpiryConfiguration {

    @Bean
    ExpirySweep consentExpirySweep(ConsentExpiryUseCase expiry,
                                   @Value("${openfinance.consent.expiry-sweep.page-size:100}") int pageSize,
                                   @Value("${openfinance.consent.expiry-sweep.max-pages-per-run:50}") int maxPagesPerRun) {
        return new ExpirySweep(expiry, pageSize, maxPagesPerRun);
    }

    public static class ExpirySweep {
        private static final Logger log = LoggerFactory.getLogger(ExpirySweep.class);

        private final ConsentExpiryUseCase expiry;
        private final int pageSize;
        private final int maxPagesPerRun;

        ExpirySweep(ConsentExpiryUseCase expiry, int pageSize, int maxPagesPerRun) {
            if (pageSize < 1 || maxPagesPerRun < 1) {
                throw new IllegalArgumentException("expiry sweep needs page-size >= 1 and max-pages-per-run >= 1");
            }
            this.expiry = expiry;
            this.pageSize = pageSize;
            this.maxPagesPerRun = maxPagesPerRun;
        }

        /** Pages until one is short or max-pages-per-run is reached; the next run continues. */
        @Scheduled(fixedDelayString = "${openfinance.consent.expiry-sweep.interval:PT1M}",
                initialDelayString = "${openfinance.consent.expiry-sweep.initial-delay:PT1M}")
        public void sweep() {
            int total = 0;
            try {
                for (int page = 0; page < maxPagesPerRun; page++) {
                    int expired = expiry.expireDueConsents(pageSize);
                    total += expired;
                    if (expired < pageSize) {
                        break;
                    }
                }
            } catch (RuntimeException e) {
                log.error("Consent expiry sweep stopped after {} consent(s): {}; the next run retries",
                        total, e.getClass().getSimpleName(), e);
                return;
            }
            if (total > 0) {
                log.info("Consent expiry sweep expired {} consent(s)", total);
            }
        }
    }
}
