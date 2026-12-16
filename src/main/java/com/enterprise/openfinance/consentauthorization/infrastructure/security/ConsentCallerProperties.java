package com.enterprise.openfinance.consentauthorization.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Who may use the Bearer API under /api/v1/consents (DPoP applies by path, so
 * /open-finance/v1/** is TPP-only):
 * <ul>
 *   <li>{@code serviceCallers}: Keycloak client ids (azp) of internal services, with
 *       realm role "service", that may read GET /api/v1/consents/{id}. Defaults to
 *       the confirmed callers, svc-pay-bulk-orchestration and svc-pay-recurring-mandates
 *       (binds a mandate to a PSU-authorised INITIATEVRP consent); add others by
 *       configuration once they are confirmed;</li>
 *   <li>{@code firstPartyClients}: FinTechBankX channels acting for a signed-in
 *       customer (list, authorize, revoke their own consents).</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "openfinance.consent")
public record ConsentCallerProperties(List<String> serviceCallers, List<String> firstPartyClients) {

    public static final List<String> DEFAULT_SERVICE_CALLERS = List.of(
            "svc-pay-bulk-orchestration",
            "svc-pay-recurring-mandates");

    public static final List<String> DEFAULT_FIRST_PARTY_CLIENTS = List.of("fintechbankx-web", "fintechbankx-mobile");

    public ConsentCallerProperties {
        serviceCallers = serviceCallers == null ? DEFAULT_SERVICE_CALLERS : List.copyOf(serviceCallers);
        firstPartyClients = firstPartyClients == null ? DEFAULT_FIRST_PARTY_CLIENTS : List.copyOf(firstPartyClients);
    }

    public boolean isServiceCaller(String clientId) {
        return clientId != null && serviceCallers.contains(clientId);
    }

    public boolean isFirstPartyClient(String clientId) {
        return clientId != null && firstPartyClients.contains(clientId);
    }
}
