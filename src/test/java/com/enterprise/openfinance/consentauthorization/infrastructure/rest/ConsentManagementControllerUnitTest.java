package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.command.AuthorizeConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.command.CreateConsentCommand;
import com.enterprise.openfinance.consentauthorization.domain.model.Consent;
import com.enterprise.openfinance.consentauthorization.domain.model.ConsentParty;
import com.enterprise.openfinance.consentauthorization.domain.port.in.ConsentManagementUseCase;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ConsentResponse;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.CreateConsentRequest;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.RevokeConsentRequest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("unit")
class ConsentManagementControllerUnitTest {

    private static final Instant NOW = Instant.parse("2026-02-09T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final String AUTHORIZATION = "DPoP test-token";
    private static final String DPOP = "dpop-proof";
    private static final String INTERACTION_ID = "interaction-id";

    private final ConsentManagementUseCase useCase = Mockito.mock(ConsentManagementUseCase.class);
    private final ConsentCallerResolver callers = Mockito.mock(ConsentCallerResolver.class);
    private final ConsentManagementController controller = new ConsentManagementController(
            useCase, callers, new ConsentOwnerOperations(useCase, CLOCK), CLOCK);

    @Test
    void shouldCreateConsentForTheCallingTppAndPassAccountIds() {
        callAs(ConsentParty.thirdParty("TPP-1"));
        CreateConsentRequest request = new CreateConsentRequest(
                "CUST-1", "TPP-1", Set.of(" read_accounts ", "READ-BALANCES", " "), Set.of("ACC-1"), "PFM", NOW.plusSeconds(3600));
        Consent created = sampleConsent("CUST-1", "TPP-1");
        Mockito.when(useCase.createConsent(Mockito.any(CreateConsentCommand.class))).thenReturn(created);

        ResponseEntity<ConsentResponse> response = controller.createConsent(AUTHORIZATION, DPOP, INTERACTION_ID, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getLocation()).hasToString("/open-finance/v1/consents/" + created.getConsentId());
        ArgumentCaptor<CreateConsentCommand> commandCaptor = ArgumentCaptor.forClass(CreateConsentCommand.class);
        Mockito.verify(useCase).createConsent(commandCaptor.capture());
        assertThat(commandCaptor.getValue().scopes()).containsExactlyInAnyOrder("READ_ACCOUNTS", "READ-BALANCES");
        assertThat(commandCaptor.getValue().accountIds()).containsExactly("ACC-1");
    }

    @Test
    void shouldRejectCreateInTheNameOfAnotherTpp() {
        callAs(ConsentParty.thirdParty("TPP-1"));
        CreateConsentRequest request = new CreateConsentRequest("CUST-1", "TPP-OTHER", Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(3600));

        assertThatThrownBy(() -> controller.createConsent(AUTHORIZATION, DPOP, INTERACTION_ID, request))
                .isInstanceOf(ConsentAccessDeniedException.class);
        Mockito.verifyNoInteractions(useCase);
    }

    @Test
    void shouldReturnNotFoundWhenConsentDoesNotExist() {
        callAs(ConsentParty.thirdParty("TPP-1"));
        Mockito.when(useCase.getConsent("CONSENT-MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.getConsent(AUTHORIZATION, DPOP, INTERACTION_ID, "CONSENT-MISSING"))
                .isInstanceOf(ConsentNotFoundException.class);
    }

    @Test
    void shouldHideAnotherTppsConsent() {
        Consent consent = sampleConsent("CUST-1", "TPP-1");
        Mockito.when(useCase.getConsent(consent.getConsentId())).thenReturn(Optional.of(consent));
        callAs(ConsentParty.thirdParty("TPP-FOREIGN"));

        assertThatThrownBy(() -> controller.getConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId()))
                .isInstanceOf(ConsentNotFoundException.class);
    }

    @Test
    void shouldListEveryConsentForTheOwningCustomerButOnlyOwnConsentsForATpp() {
        Consent mine = sampleConsent("CUST-2", "TPP-2");
        Consent other = sampleConsent("CUST-2", "TPP-9");
        Mockito.when(useCase.listConsentsByCustomer("CUST-2")).thenReturn(List.of(mine, other));

        callAs(ConsentParty.customer("CUST-2"));
        assertThat(controller.listConsentsByCustomer(AUTHORIZATION, DPOP, INTERACTION_ID, "CUST-2").getBody()).hasSize(2);

        callAs(ConsentParty.thirdParty("TPP-2"));
        List<ConsentResponse> tppView = controller.listConsentsByCustomer(AUTHORIZATION, DPOP, INTERACTION_ID, "CUST-2").getBody();
        assertThat(tppView).extracting(ConsentResponse::participantId).containsExactly("TPP-2");
    }

    @Test
    void shouldLetOnlyTheOwningCustomerAuthorize() {
        Consent consent = sampleConsent("CUST-3", "TPP-3");
        Mockito.when(useCase.getConsent(consent.getConsentId())).thenReturn(Optional.of(consent));
        Consent authorized = sampleConsent("CUST-3", "TPP-3");
        authorized.authorize(Set.of("ACC-1"), (customerId, accountId) -> true, NOW.plusSeconds(10));
        Mockito.when(useCase.authorizeConsent(Mockito.any(AuthorizeConsentCommand.class))).thenReturn(Optional.of(authorized));

        callAs(ConsentParty.thirdParty("TPP-3"));
        assertThatThrownBy(() -> controller.authorizeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId()))
                .isInstanceOf(ConsentAccessDeniedException.class);

        callAs(ConsentParty.thirdPartyForCustomer("TPP-3", "CUST-3"));
        assertThatThrownBy(() -> controller.authorizeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId()))
                .isInstanceOf(ConsentAccessDeniedException.class);

        callAs(ConsentParty.customer("CUST-OTHER"));
        assertThatThrownBy(() -> controller.authorizeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId()))
                .isInstanceOf(ConsentNotFoundException.class);

        callAs(ConsentParty.customer("CUST-3"));
        ResponseEntity<ConsentResponse> response = controller.authorizeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().status().name()).isEqualTo("AUTHORIZED");
    }

    @Test
    void shouldReturnNotFoundWhenAuthorizingMissingConsent() {
        callAs(ConsentParty.customer("CUST-1"));
        Mockito.when(useCase.getConsent("CONSENT-MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.authorizeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, "CONSENT-MISSING"))
                .isInstanceOf(ConsentNotFoundException.class);
    }

    @Test
    void shouldRevokeForTheOwningTppAndRefuseInternalServices() {
        Consent consent = sampleConsent("CUST-4", "TPP-4");
        Mockito.when(useCase.getConsent(consent.getConsentId())).thenReturn(Optional.of(consent));
        Consent revoked = sampleConsent("CUST-4", "TPP-4");
        revoked.revoke("Customer request", NOW.plusSeconds(20));
        Mockito.when(useCase.revokeConsent(consent.getConsentId(), "Customer request")).thenReturn(Optional.of(revoked));

        callAs(ConsentParty.internalService("svc-of-retail-data"));
        assertThatThrownBy(() -> controller.revokeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId(),
                new RevokeConsentRequest("Customer request")))
                .isInstanceOf(ConsentAccessDeniedException.class);

        callAs(ConsentParty.thirdParty("TPP-4"));
        ResponseEntity<ConsentResponse> response = controller.revokeConsent(
                AUTHORIZATION, DPOP, INTERACTION_ID, consent.getConsentId(), new RevokeConsentRequest("Customer request"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().status().name()).isEqualTo("REVOKED");
    }

    @Test
    void shouldReturnNotFoundWhenRevokingMissingConsent() {
        callAs(ConsentParty.thirdParty("TPP-1"));
        Mockito.when(useCase.getConsent("CONSENT-MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.revokeConsent(AUTHORIZATION, DPOP, INTERACTION_ID, "CONSENT-MISSING",
                new RevokeConsentRequest("reason"))).isInstanceOf(ConsentNotFoundException.class);
    }

    @Test
    void shouldRejectAnyAuthorizationSchemeOtherThanDpop() {
        CreateConsentRequest request = new CreateConsentRequest("CUST-5", "TPP-5", Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(3600));

        assertThatThrownBy(() -> controller.createConsent("Basic dXNlcjpwYXNz", DPOP, INTERACTION_ID, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DPoP");
        assertThatThrownBy(() -> controller.createConsent("Bearer test-token", DPOP, INTERACTION_ID, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DPoP");
    }

    @Test
    void shouldRejectBlankInteractionIdHeader() {
        assertThatThrownBy(() -> controller.listConsentsByCustomer(AUTHORIZATION, DPOP, " ", "CUST-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("X-FAPI-Interaction-ID header is required");
    }

    private void callAs(ConsentParty party) {
        Mockito.when(callers.currentParty()).thenReturn(party);
    }

    private static Consent sampleConsent(String customerId, String participantId) {
        return Consent.create(
                new CreateConsentCommand(customerId, participantId, Set.of("ReadAccounts"), "PFM", NOW.plusSeconds(3600)),
                CLOCK);
    }
}
