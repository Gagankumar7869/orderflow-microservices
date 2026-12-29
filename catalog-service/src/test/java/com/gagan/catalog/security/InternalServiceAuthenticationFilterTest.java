package com.gagan.catalog.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class InternalServiceAuthenticationFilterTest {

    private static final String VALID_KEY = "test-only-internal-service-key";

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void validInternalKey_WithServiceName_ShouldAuthenticateWithCallerPrincipalAndInternalRole() throws Exception {
        InternalServiceAuthenticationFilter filter = new InternalServiceAuthenticationFilter(VALID_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/products/1/reserve-stock");
        request.addHeader(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, VALID_KEY);
        request.addHeader(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(auth);
        assertEquals("order-service", auth.getName());
        assertTrue(auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_INTERNAL_SERVICE".equals(a.getAuthority())));
    }

    @Test
    void validInternalKey_WithoutServiceName_ShouldDefaultPrincipalToInternalService() throws Exception {
        InternalServiceAuthenticationFilter filter = new InternalServiceAuthenticationFilter(VALID_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/products/1/reserve-stock");
        request.addHeader(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, VALID_KEY);

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(auth);
        assertEquals("internal-service", auth.getName());
    }

    @Test
    void invalidInternalKey_ShouldRejectAndClearExistingSecurityContext() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "stale-user", null, List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
                )
        );

        InternalServiceAuthenticationFilter filter = new InternalServiceAuthenticationFilter(VALID_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/products/1/reserve-stock");
        request.addHeader(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, "wrong-key");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void missingInternalKey_ShouldLeaveContextEmptyAndContinueChain() throws Exception {
        InternalServiceAuthenticationFilter filter = new InternalServiceAuthenticationFilter(VALID_KEY);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/products/1/reserve-stock");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void blankConfiguredKey_ShouldFailClosedAndRejectProvidedKey() throws Exception {
        InternalServiceAuthenticationFilter filter = new InternalServiceAuthenticationFilter("   ");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/products/1/reserve-stock");
        request.addHeader(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, VALID_KEY);

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
