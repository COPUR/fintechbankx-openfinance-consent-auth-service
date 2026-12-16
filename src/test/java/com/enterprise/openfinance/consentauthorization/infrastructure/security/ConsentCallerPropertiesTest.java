package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class ConsentCallerPropertiesTest {

    @Test
    void defaultsToTheConfirmedServiceCallersAndTheTwoFirstPartyChannels() {
        ConsentCallerProperties properties = new ConsentCallerProperties(null, null);

        assertThat(properties.serviceCallers()).containsExactly("svc-pay-bulk-orchestration", "svc-pay-recurring-mandates");
        assertThat(properties.isServiceCaller("svc-pay-initiation-settlement")).isFalse();
        assertThat(properties.isServiceCaller("svc-pay-request-to-pay")).isFalse();
        assertThat(properties.isServiceCaller("svc-pay-recurring-mandates")).isTrue();
        assertThat(properties.isServiceCaller("svc-pay-bulk-orchestration")).isTrue();
        assertThat(properties.isServiceCaller("svc-of-retail-data")).isFalse();
        assertThat(properties.isServiceCaller(null)).isFalse();
        assertThat(properties.isFirstPartyClient("fintechbankx-mobile")).isTrue();
        assertThat(properties.isFirstPartyClient("TPP-1")).isFalse();
    }

    @Test
    void configuredListsReplaceTheDefaults() {
        ConsentCallerProperties properties = new ConsentCallerProperties(List.of("svc-a"), List.of());

        assertThat(properties.isServiceCaller("svc-pay-bulk-orchestration")).isFalse();
        assertThat(properties.isServiceCaller("svc-a")).isTrue();
        assertThat(properties.isFirstPartyClient("fintechbankx-web")).isFalse();
    }
}
