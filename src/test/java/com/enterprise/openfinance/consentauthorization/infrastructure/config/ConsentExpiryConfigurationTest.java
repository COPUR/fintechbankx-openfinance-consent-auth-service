package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentExpiryUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConsentExpiryConfigurationTest {

    private final ConsentExpiryUseCase useCase = mock(ConsentExpiryUseCase.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ConsentExpiryConfiguration.class)
            .withBean(ConsentExpiryUseCase.class, () -> useCase);

    @Test
    void theSweepIsScheduledByDefault() {
        runner.run(context -> assertThat(context).hasSingleBean(ConsentExpiryConfiguration.ExpirySweep.class));
    }

    @Test
    void theSweepCanBeSwitchedOff() {
        runner.withPropertyValues("openfinance.consent.expiry-sweep.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ConsentExpiryConfiguration.ExpirySweep.class));
    }

    @Test
    void aRunTakesPagesUntilOneIsShortAndStopsAtTheMaximum() {
        when(useCase.expireDueConsents(2)).thenReturn(2, 2, 1);
        new ConsentExpiryConfiguration.ExpirySweep(useCase, 2, 10).sweep();
        verify(useCase, times(3)).expireDueConsents(2);

        ConsentExpiryUseCase busy = mock(ConsentExpiryUseCase.class);
        when(busy.expireDueConsents(5)).thenReturn(5);
        new ConsentExpiryConfiguration.ExpirySweep(busy, 5, 3).sweep();
        verify(busy, times(3)).expireDueConsents(5);
    }

    @Test
    void aFailingPageEndsTheRunWithoutPropagating() {
        when(useCase.expireDueConsents(2)).thenThrow(new IllegalStateException("database down"));
        new ConsentExpiryConfiguration.ExpirySweep(useCase, 2, 10).sweep();
        verify(useCase, times(1)).expireDueConsents(2);
    }
}
