package com.enterprise.openfinance.consentauthorization.domain.model;

/**
 * The authenticated caller of a consent operation, as derived from its access
 * token (never from the request body). Exactly one kind:
 * <ul>
 *   <li>{@link Kind#THIRD_PARTY}: a TPP client (participantId = its client id). It may
 *       carry the signed-in PSU's customer id, which only limits which customer it may
 *       create consents for; it never grants access to that customer's other consents
 *       and never lets the TPP authorize.</li>
 *   <li>{@link Kind#CUSTOMER}: the PSU in FinTechBankX's own first-party channel; the
 *       only party that authorizes a consent.</li>
 *   <li>{@link Kind#INTERNAL_SERVICE}: an allow-listed platform service; read only.</li>
 * </ul>
 */
public record ConsentParty(Kind kind, String participantId, String customerId) {

    public enum Kind { THIRD_PARTY, CUSTOMER, INTERNAL_SERVICE }

    public ConsentParty {
        if (kind == null) {
            throw new IllegalArgumentException("a consent party needs a kind");
        }
        participantId = blankToNull(participantId);
        customerId = blankToNull(customerId);
        if (kind == Kind.CUSTOMER && customerId == null) {
            throw new IllegalArgumentException("a customer party needs a customer id");
        }
        if (kind != Kind.CUSTOMER && participantId == null) {
            throw new IllegalArgumentException("a participant or service party needs a client id");
        }
    }

    public static ConsentParty thirdParty(String participantId) {
        return new ConsentParty(Kind.THIRD_PARTY, participantId, null);
    }

    /** A TPP acting for a signed-in PSU; the customer id restricts creation only. */
    public static ConsentParty thirdPartyForCustomer(String participantId, String customerId) {
        return new ConsentParty(Kind.THIRD_PARTY, participantId, customerId);
    }

    /** The PSU in a first-party channel ({@code channelClientId} is informational). */
    public static ConsentParty customer(String customerId) {
        return new ConsentParty(Kind.CUSTOMER, null, customerId);
    }

    public static ConsentParty customer(String channelClientId, String customerId) {
        return new ConsentParty(Kind.CUSTOMER, channelClientId, customerId);
    }

    public static ConsentParty internalService(String clientId) {
        return new ConsentParty(Kind.INTERNAL_SERVICE, clientId, null);
    }

    public boolean internalService() {
        return kind == Kind.INTERNAL_SERVICE;
    }

    /** Only a TPP creates consents, in its own name, and for its signed-in PSU when it has one. */
    public boolean mayCreateFor(String requestedParticipantId, String requestedCustomerId) {
        if (kind != Kind.THIRD_PARTY || !participantId.equals(requestedParticipantId)) {
            return false;
        }
        return customerId == null || customerId.equals(requestedCustomerId);
    }

    /**
     * The PSU (first-party channel) may list every consent of their own; internal
     * services may list any. A TPP sees only its own consents in a listing.
     */
    public boolean mayListConsentsOf(String requestedCustomerId) {
        return kind == Kind.INTERNAL_SERVICE || (kind == Kind.CUSTOMER && customerId.equals(requestedCustomerId));
    }

    boolean isParticipant(String id) {
        return kind == Kind.THIRD_PARTY && participantId.equals(id);
    }

    boolean isCustomer(String id) {
        return kind == Kind.CUSTOMER && customerId.equals(id);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
