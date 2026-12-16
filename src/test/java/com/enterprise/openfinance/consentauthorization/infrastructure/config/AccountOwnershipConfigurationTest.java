package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;
import com.enterprise.openfinance.consentauthorization.infrastructure.account.DirectoryAccountOwnershipAdapter;
import com.enterprise.openfinance.consentauthorization.infrastructure.account.TrustedChannelAccountOwnershipAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class AccountOwnershipConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(AccountOwnershipConfiguration.class);

    @Test
    void trustedChannelIsTheInterimDefault() {
        runner.run(context -> assertThat(context.getBean(AccountOwnershipPort.class))
                .isInstanceOf(TrustedChannelAccountOwnershipAdapter.class));
    }

    @Test
    void directoryModeUsesTheDirectoryAdapter() {
        runner.withPropertyValues("openfinance.consent.account-ownership.mode=directory",
                        "openfinance.consent.account-ownership.directory.base-url=https://accounts.internal.example/v1")
                .run(context -> assertThat(context.getBean(AccountOwnershipPort.class))
                        .isInstanceOf(DirectoryAccountOwnershipAdapter.class));
    }

    @Test
    void directoryModeWithoutABaseUrlDoesNotStart() {
        runner.withPropertyValues("openfinance.consent.account-ownership.mode=directory")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void anUnknownModeLeavesNoPortSoTheServiceDoesNotStart() {
        runner.withPropertyValues("openfinance.consent.account-ownership.mode=anything")
                .run(context -> assertThat(context).doesNotHaveBean(AccountOwnershipPort.class));
    }
}
