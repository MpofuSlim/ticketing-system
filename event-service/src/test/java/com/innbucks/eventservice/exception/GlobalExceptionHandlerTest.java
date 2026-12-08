package com.innbucks.eventservice.exception;

import com.innbucks.eventservice.dto.ApiResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.mockito.Mockito;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void unreadableBody_withABadDateTime_is400_naming_the_format_notA500() {
        // A date-only startDateTime (or salesStartDateTime) used to fall to the
        // RuntimeException catch-all and answer 500 "An unexpected error".
        var parse = new java.time.format.DateTimeParseException("Text '2026-11-14' could not be parsed",
                "2026-11-14", 10);
        var ex = new org.springframework.http.converter.HttpMessageNotReadableException(
                "JSON parse error", new RuntimeException("wrapped", parse),
                new org.springframework.mock.http.MockHttpInputMessage(new byte[0]));

        ResponseEntity<ApiResult<Void>> response = handler.handleUnreadable(ex);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("400 BAD_REQUEST", response.getBody().getCode());
        assertEquals("A date or time in the request is not valid. Send it like 2026-11-14T10:00:00.",
                response.getBody().getMessage());
        assertNull(response.getBody().getData());
    }

    @Test
    void unreadableBody_otherwise_is400_notValidJson() {
        var ex = new org.springframework.http.converter.HttpMessageNotReadableException(
                "JSON parse error", new RuntimeException("Unexpected character"),
                new org.springframework.mock.http.MockHttpInputMessage(new byte[0]));

        ResponseEntity<ApiResult<Void>> response = handler.handleUnreadable(ex);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("The request body is not valid JSON.", response.getBody().getMessage());
    }

    @Test
    void optimisticLockFailure_returns409Conflict() {
        ObjectOptimisticLockingFailureException ex = new ObjectOptimisticLockingFailureException(
                "com.innbucks.eventservice.entity.Event", "id-123");

        ResponseEntity<ApiResult<Void>> response = handler.handleOptimisticLock(ex);

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        ApiResult<Void> body = response.getBody();
        assertNotNull(body);
        assertEquals("409 CONFLICT", body.getCode());
        assertEquals("Event was modified by another request. Please refetch and retry.", body.getMessage());
        assertNull(body.getData());
    }

    @Test
    void handleNotFound_returns404WithMessage() {
        ResponseEntity<ApiResult<Void>> resp = handler.handleNotFound(new NotFoundException("Event not found"));
        assertEquals(HttpStatus.NOT_FOUND, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("Event not found", resp.getBody().getMessage());
    }

    @Test
    void handleBadRequest_returns400WithMessage() {
        ResponseEntity<ApiResult<Void>> resp = handler.handleBadRequest(
                new BadRequestException("count must be positive"));
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("count must be positive", resp.getBody().getMessage());
    }

    @Test
    void handleConflict_returns409WithMessage() {
        ResponseEntity<ApiResult<Void>> resp = handler.handleConflict(
                new ConflictException("Insufficient availability"));
        assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("Insufficient availability", resp.getBody().getMessage());
    }

    @Test
    void handleForbidden_returns403WithMessage() {
        ResponseEntity<ApiResult<Void>> resp = handler.handleForbidden(
                new ForbiddenException("You are not authorized to update this event"));
        assertEquals(HttpStatus.FORBIDDEN, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("You are not authorized to update this event", resp.getBody().getMessage());
    }

    @Test
    void handleConstraintViolation_returns400WithViolationMessage_notSwallowedAs500() {
        // @Validated + @Min/@Max on @RequestParam pagination fires a
        // ConstraintViolationException when a client sends size=999999. Without
        // the dedicated handler it falls to the RuntimeException catch-all and
        // surfaces as a sanitised 500 — wrong status.
        ConstraintViolation<?> violation = Mockito.mock(ConstraintViolation.class);
        jakarta.validation.Path path = Mockito.mock(jakarta.validation.Path.class);
        Mockito.when(path.toString()).thenReturn("getActiveEvents.size");
        jakarta.validation.Path.Node methodNode = Mockito.mock(jakarta.validation.Path.Node.class);
        Mockito.when(methodNode.getName()).thenReturn("getActiveEvents");
        jakarta.validation.Path.Node sizeNode = Mockito.mock(jakarta.validation.Path.Node.class);
        Mockito.when(sizeNode.getName()).thenReturn("size");
        Mockito.when(path.iterator()).thenAnswer(i -> java.util.List.of(methodNode, sizeNode).iterator());
        Mockito.when(violation.getPropertyPath()).thenReturn(path);
        Mockito.when(violation.getMessage()).thenReturn("must be less than or equal to 100");

        ResponseEntity<ApiResult<Void>> resp = handler.handleConstraintViolation(
                new ConstraintViolationException(Set.of(violation)));
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("size must be less than or equal to 100", resp.getBody().getMessage());
    }

    @Test
    void handleResponseStatusException_honoursEmbeddedStatus_notSwallowedByRuntimeCatchAll() {
        // ResponseStatusException extends RuntimeException, so without the
        // dedicated handler the RuntimeException catch-all swallows it and
        // surfaces every deliberate 4xx throw as a sanitised 500.
        ResponseEntity<ApiResult<Void>> resp = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found"));
        assertEquals(HttpStatus.NOT_FOUND, resp.getStatusCode());
        assertEquals("Event not found", resp.getBody().getMessage());
    }

    @Test
    void handleRuntime_returns500WithSanitisedMessage_andDoesNotLeakInternals() {
        // Pre-refactor a bare RuntimeException (e.g. a DataIntegrityViolation
        // bubbling up) was returned to the client as 400 with the raw exception
        // message. After: 500 with a generic message. The string-sniffing
        // "contains 'not found' → 404" branch is also gone — the typed
        // NotFoundException covers that path explicitly.
        ResponseEntity<ApiResult<Void>> resp = handler.handleRuntime(
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"events_pkey\""));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("An unexpected error occurred. Please try again.", resp.getBody().getMessage());
        assertFalse(resp.getBody().getMessage().toLowerCase().contains("duplicate"));
        assertFalse(resp.getBody().getMessage().toLowerCase().contains("constraint"));
    }

    @Test
    void handleRuntime_neverUpgradesNotFoundStringToNotFound() {
        // The old handler used to map any message containing "not found"
        // (case-insensitive) to a 404. Pin that this is gone — only typed
        // NotFoundException maps to 404 now.
        ResponseEntity<ApiResult<Void>> resp = handler.handleRuntime(
                new RuntimeException("Something not found in cache"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, resp.getStatusCode());
    }

    /** Stands in for a {@code @Validated} controller's list endpoint. */
    static class PagedList {
        public void getAllEvents(@jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(100) int size) {
        }
    }

    private static jakarta.validation.ConstraintViolationException pageSizeViolation(int size) throws Exception {
        java.lang.reflect.Method method = PagedList.class.getMethod("getAllEvents", int.class);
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
        // Was "getAllEvents.size must be less than or equal to 100" (the Foundry portal showed it).
        assertEquals("size must be less than or equal to 100", response.getBody().getMessage());
    }

    @Test
    void pageSizeTooSmall_is400_namingTheParameter() throws Exception {
        var response = handler.handleConstraintViolation(pageSizeViolation(0));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("size must be greater than or equal to 1", response.getBody().getMessage());
    }
}
