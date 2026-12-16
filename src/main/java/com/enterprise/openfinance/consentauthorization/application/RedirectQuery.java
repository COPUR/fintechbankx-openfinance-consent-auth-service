package com.enterprise.openfinance.consentauthorization.application;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Appends query parameters to a client's redirect URI with the JDK only (no Spring Web
 * in the application layer). Values are percent-encoded per RFC 3986 (everything but
 * the unreserved characters), so a value such as {@code state} can never add or
 * override a parameter. The client's own query is kept; a fragment stays last.
 */
final class RedirectQuery {

    private RedirectQuery() {
    }

    static String append(String redirectUri, Map<String, String> parameters) {
        int hash = redirectUri.indexOf('#');
        String base = hash < 0 ? redirectUri : redirectUri.substring(0, hash);
        String fragment = hash < 0 ? "" : redirectUri.substring(hash);
        StringBuilder uri = new StringBuilder(base);
        char separator = base.indexOf('?') < 0 ? '?' : (base.endsWith("?") || base.endsWith("&") ? 0 : '&');
        for (Map.Entry<String, String> parameter : parameters.entrySet()) {
            if (separator != 0) {
                uri.append(separator);
            }
            uri.append(encode(parameter.getKey())).append('=').append(encode(parameter.getValue()));
            separator = '&';
        }
        return uri.append(fragment).toString();
    }

    static Map<String, String> of(String... keysAndValues) {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            if (keysAndValues[i + 1] != null && !keysAndValues[i + 1].isBlank()) {
                parameters.put(keysAndValues[i], keysAndValues[i + 1]);
            }
        }
        return parameters;
    }

    private static String encode(String value) {
        StringBuilder encoded = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~') {
                encoded.append(c);
            } else {
                encoded.append('%').append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xF, 16)))
                        .append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
            }
        }
        return encoded.toString();
    }
}
