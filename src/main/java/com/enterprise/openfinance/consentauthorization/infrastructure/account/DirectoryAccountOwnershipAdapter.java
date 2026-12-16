package com.enterprise.openfinance.consentauthorization.infrastructure.account;

import com.enterprise.openfinance.consentauthorization.domain.exception.AccountDirectoryUnavailableException;
import com.enterprise.openfinance.consentauthorization.domain.port.out.AccountOwnershipPort;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * openfinance.consent.account-ownership.mode=directory: asks the account directory
 * {@code GET <base-url>/customers/{customerId}/accounts/{accountId}}.
 * 200 = held by the customer, 404 = not held; anything else (other status,
 * timeout, connection error) throws {@link AccountDirectoryUnavailableException},
 * so authorization fails closed.
 */
public class DirectoryAccountOwnershipAdapter implements AccountOwnershipPort {

    private final HttpClient http;
    private final URI baseUrl;
    private final Duration timeout;

    public DirectoryAccountOwnershipAdapter(HttpClient http, URI baseUrl, Duration timeout) {
        if (baseUrl == null || baseUrl.toString().isBlank()) {
            throw new IllegalArgumentException(
                    "openfinance.consent.account-ownership.directory.base-url is required in directory mode");
        }
        this.http = http;
        String base = baseUrl.toString();
        this.baseUrl = URI.create(base.endsWith("/") ? base.substring(0, base.length() - 1) : base);
        this.timeout = timeout;
    }

    @Override
    public boolean isOwnedBy(String customerId, String accountId) {
        URI uri = URI.create(baseUrl + "/customers/" + encode(customerId) + "/accounts/" + encode(accountId));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET()
                .header("Accept", "application/json").build();
        int status;
        try {
            status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AccountDirectoryUnavailableException("account directory call interrupted");
        } catch (IOException | RuntimeException e) {
            // The cause is dropped on purpose: transport messages can echo the request URI,
            // which holds the customer and account ids. Only the exception class is kept.
            throw new AccountDirectoryUnavailableException("account directory unreachable (" + e.getClass().getSimpleName() + ")");
        }
        return switch (status) {
            case 200 -> true;
            case 404 -> false;
            default -> throw new AccountDirectoryUnavailableException("account directory answered HTTP " + status);
        };
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
