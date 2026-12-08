package com.innbucks.userservice.exception;

import com.innbucks.userservice.dto.ApiResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Pins the contract of {@link GlobalExceptionHandler}. Focused on the
 * handlers that need a regression guard outside the controller security
 * tests — currently the ResponseStatusException defence-in-depth handler.
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void responseStatusException_honoursEmbeddedStatusAndReason_notSwallowedByRuntimeCatchAll() {
        // ResponseStatusException extends RuntimeException — without this
        // dedicated handler the @ExceptionHandler(RuntimeException.class)
        // catch-all below would downgrade every deliberate 4xx to a generic
        // 400 with the raw reason text. ShopStaffService still throws
        // ResponseStatusException for 401/403/400; those must reach the
        // client correctly.
        ResponseEntity<ApiResult<Void>> resp = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required"));
        assertEquals(HttpStatus.UNAUTHORIZED, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("Authentication required", resp.getBody().getMessage());
    }

    @Test
    void staffPolicy_isNoStoreOnTheSupportSurfaceOnly() {
        org.springframework.mock.web.MockHttpServletRequest support =
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/admin/support/console-users/1042/unlock");
        org.springframework.mock.web.MockHttpServletRequest roles =
                new org.springframework.mock.web.MockHttpServletRequest("PUT", "/admin/roles/CALL_CENTER_AGENT/permissions");
        assertEquals("no-store", handler.handleStaffPolicy(new AuditUnavailableException(null), support)
                .getHeaders().getCacheControl());
        // Unchanged elsewhere: the same refusal on a non-support path sets no Cache-Control.
        org.junit.jupiter.api.Assertions.assertNull(handler.handleStaffPolicy(new AuditUnavailableException(null), roles)
                .getHeaders().getCacheControl());
    }

    @Test
    void responseStatusException_fallsBackToStatusReasonPhrase_whenReasonIsNull() {
        ResponseEntity<ApiResult<Void>> resp = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("Forbidden", resp.getBody().getMessage());
    }

    @Test
    void runtimeCatchAll_replacesRawMessage_withFriendlyText() {
        // Defence-in-depth: an untyped RuntimeException slipping through any
        // service must NOT leak its raw text (could be a stack-trace fragment,
        // table name, etc.). The user sees the friendly fallback; the raw
        // text only reaches the log. The descriptive-error fix means
        // registration paths now throw typed ResponseStatusException instead
        // and bypass this — but the safety net stays.
        ResponseEntity<ApiResult<Void>> resp = handler.handleRuntime(
                new RuntimeException("constraint uk_users_email violated near \"...)"));
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("We couldn't process your request. Please try again.",
                resp.getBody().getMessage());
    }

    @Test
    void registrationErrors_surfaceTheirDescriptiveReason_notTheCatchAllPlaceholder() {
        // The bug this contract pins: AuthService.register and
        // CustomerService.loadProfile used to throw bare RuntimeException,
        // and the registering user saw "We couldn't process your request"
        // instead of the actual reason (email/phone already registered,
        // service bundle missing, profile missing, etc.). Each typed
        // ResponseStatusException must reach the wire with its descriptive
        // reason intact so the FE can render something the user can act on.
        for (String reason : new String[]{
                "Email already registered",
                "Phone number already registered",
                "Please select at least one service to register for.",
                "We don't recognise the service 'pop-rock'. Available services: [LOYALTY, TICKETING].",
                "This account isn't a customer account.",
                "We couldn't find your customer profile. Please contact support."
        }) {
            ResponseEntity<ApiResult<Void>> resp = handler.handleResponseStatus(
                    new ResponseStatusException(HttpStatus.BAD_REQUEST, reason));
            assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode(), reason);
            assertNotNull(resp.getBody(), reason);
            assertEquals(reason, resp.getBody().getMessage(),
                    "descriptive registration error must reach the wire verbatim");
        }
    }

    /** Stands in for a {@code @Validated} controller's list endpoint. */
    static class PagedList {
        public void listNotifications(@jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(100) int size) {
        }
    }

    private static jakarta.validation.ConstraintViolationException pageSizeViolation(int size) throws Exception {
        java.lang.reflect.Method method = PagedList.class.getMethod("listNotifications", int.class);
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            java.util.Set<jakarta.validation.ConstraintViolation<PagedList>> violations = factory.getValidator()
                    .forExecutables().validateParameters(new PagedList(), method, new Object[]{size});
            return new jakarta.validation.ConstraintViolationException(violations);
        }
    }

    @Test
    void pageSizeTooLarge_is400_namingTheParameter_neverTheJavaMethod() throws Exception {
        var response = handler.handleConstraintViolation(pageSizeViolation(1000));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("400 BAD_REQUEST", response.getBody().getCode());
        // Was "listNotifications.size must be less than or equal to 100" (the Foundry portal showed it).
        assertEquals("size must be less than or equal to 100", response.getBody().getMessage());
    }

    @Test
    void pageSizeTooSmall_is400_namingTheParameter() throws Exception {
        var response = handler.handleConstraintViolation(pageSizeViolation(0));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("size must be greater than or equal to 1", response.getBody().getMessage());
    }
}
