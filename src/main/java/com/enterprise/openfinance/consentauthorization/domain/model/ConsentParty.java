package com.enterprise.openfinance.consentauthorization.domain.model;

/**
 * The authenticated caller of a consent operation, as derived from its access
 * token (never from the request body): the TPP client id, the PSU's internal
 * customer id, or both when a TPP acts for a signed-in PSU. Internal platform
 * services (client-credentials, realm role "service") may read consents only.
 */
public record ConsentParty(String participantId, String customerId, boolean internalService) {

    public ConsentParty {
        participantId = blankToNull(participantId);
        customerId = blankToNull(customerId);
        if (participantId == null && customerId == null) {
            throw new IllegalArgumentException("a consent party needs a participant or customer id");
        }
    }

    public static ConsentParty thirdParty(String participantId) {
        return new ConsentParty(participantId, null, false);
    }

    public static ConsentParty customer(String customerId) {
        return new ConsentParty(null, customerId, false);
    }

    public static ConsentParty internalService(String clientId) {
        return new ConsentParty(clientId, null, true);
    }

    /** Only a TPP creates consents, in its own name, and for its signed-in PSU when it has one. */
    public boolean mayCreateFor(String requestedParticipantId, String requestedCustomerId) {
        if (internalService || participantId == null || !participantId.equals(requestedParticipantId)) {
            return false;
        }
        return customerId == null || customerId.equals(requestedCustomerId);
    }

    /** A PSU (or a TPP acting for that PSU) may list every consent of that PSU; internal services may list any. */
    public boolean mayListConsentsOf(String requestedCustomerId) {
        return internalService || (customerId != null && customerId.equals(requestedCustomerId));
    }

    boolean isParticipant(String id) {
        return !internalService && participantId != null && participantId.equals(id);
    }

    boolean isCustomer(String id) {
        return customerId != null && customerId.equals(id);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
