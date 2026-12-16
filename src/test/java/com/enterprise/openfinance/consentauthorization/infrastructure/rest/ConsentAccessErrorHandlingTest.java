package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentAccessErrorHandlingTest {

    private final ConsentExceptionHandler handler = new ConsentExceptionHandler();

    @Test
    void mapsAccessAuthenticationAndConcurrencyFailures() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-FAPI-Interaction-ID", "ix-1");

        ResponseEntity<ErrorResponse> forbidden = handler.handleForbidden(new ConsentAccessDeniedException("no"), request);
        ResponseEntity<ErrorResponse> unauthenticated =
                handler.handleUnauthenticated(new AuthenticationCredentialsNotFoundException("who"), request);
        ResponseEntity<ErrorResponse> conflict = handler.handleConcurrentUpdate(
                new ObjectOptimisticLockingFailureException(Object.class, "CONSENT-1"), request);

        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(forbidden.getBody().interactionId()).isEqualTo("ix-1");
        assertThat(unauthenticated.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody().code()).isEqualTo("CONCURRENT_UPDATE");
    }

    @Test
    void correlationFilterKeepsSafeInteractionIdsAndReplacesUnsafeOnes() throws Exception {
        CorrelationIdFilter filter = new CorrelationIdFilter();

        MockHttpServletRequest safe = new MockHttpServletRequest();
        safe.addHeader(CorrelationIdFilter.HEADER, "abc-123");
        MockHttpServletResponse safeResponse = new MockHttpServletResponse();
        filter.doFilter(safe, safeResponse, new MockFilterChain());
        assertThat(safeResponse.getHeader(CorrelationIdFilter.HEADER)).isEqualTo("abc-123");

        MockHttpServletRequest unsafe = new MockHttpServletRequest();
        unsafe.addHeader(CorrelationIdFilter.HEADER, "bad value\r\ninjected");
        MockHttpServletResponse unsafeResponse = new MockHttpServletResponse();
        filter.doFilter(unsafe, unsafeResponse, new MockFilterChain());
        assertThat(unsafeResponse.getHeader(CorrelationIdFilter.HEADER)).hasSize(36).doesNotContain("injected");
    }
}
