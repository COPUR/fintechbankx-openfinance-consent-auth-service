package com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * The PSU's account selection when authorizing a consent in the first-party channel.
 *
 * @param accountIds internal account ids (never raw account numbers) the consent will
 *                   cover; must be held by the customer, must be among the TPP's
 *                   requested accounts when it requested any, and is required for
 *                   account-reading scopes. Omitted or empty = no account access.
 */
public record AuthorizeConsentRequest(@Size(max = 100) Set<@NotBlank @Size(max = 64) String> accountIds) {
}
