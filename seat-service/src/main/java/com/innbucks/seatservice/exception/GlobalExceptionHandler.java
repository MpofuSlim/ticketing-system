package com.innbucks.seatservice.exception;

import com.innbucks.seatservice.dto.ApiResult;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(AuthenticationException.class)
    public void handleAuthentication(AuthenticationException ex) throws AuthenticationException {
        throw ex;
    }

    @ExceptionHandler(AccessDeniedException.class)
    public void handleAccessDenied(AccessDeniedException ex) throws AccessDeniedException {
        throw ex;
    }

    /**
     * @Valid bean-validation failures on @RequestBody. Returns field-level
     * messages keyed by field name in data.fields — see the matching handler
     * in user-service / event-service / loyalty-service for the rationale
     * (one response shape across the API so the frontend has one render
     * path for validation errors).
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (var fe : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fe.getField(),
                    fe.getDefaultMessage() == null ? "Invalid value" : fe.getDefaultMessage());
        }
        log.warn("Validation failed fields={}", fields);
        return ResponseEntity.badRequest().body(ApiResult.<Map<String, String>>builder()
                .code("400 BAD_REQUEST")
                .message("Validation failed")
                .data(fields)
                .build());
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiResult<Void>> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        log.warn("Optimistic lock conflict: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResult.error(HttpStatus.CONFLICT,
                        "Seat was modified by another request. Please retry."));
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiResult<Void>> handleNotFound(NotFoundException ex) {
        log.warn("NotFound: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResult.error(HttpStatus.NOT_FOUND, ex.getMessage()));
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiResult<Void>> handleBadRequest(BadRequestException ex) {
        log.warn("BadRequest: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiResult<Object>> handleConflict(ConflictException ex) {
        log.warn("Conflict: {}", ex.getMessage());
        Object data = ex.getErrorCode() == null ? null : java.util.Map.of("errorCode", ex.getErrorCode());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResult.of(HttpStatus.CONFLICT, ex.getMessage(), data));
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiResult<Void>> handleForbidden(ForbiddenException ex) {
        log.warn("Forbidden: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.error(HttpStatus.FORBIDDEN, ex.getMessage()));
    }

    /**
     * 503, not the RuntimeException catch-all's 500: the request is well-formed
     * and the server is healthy — a dependency needed to authorize it could not
     * be reached, and retrying unchanged is the correct client behaviour.
     */
    @ExceptionHandler(ServiceUnavailableException.class)
    public ResponseEntity<ApiResult<Void>> handleServiceUnavailable(ServiceUnavailableException ex) {
        log.warn("Service unavailable: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResult.error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage()));
    }

    /**
     * Class-level {@code @Validated} + {@code @Min}/{@code @Max} on
     * {@code @RequestParam} fires this exception when a client sends, e.g.
     * {@code size=999999}. Without the handler it would fall to the
     * RuntimeException catch-all and return a sanitised 500.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResult<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        String msg = ex.getConstraintViolations().stream()
                .map(v -> parameterName(v) + " " + v.getMessage())
                .findFirst()
                .orElse("Invalid request parameter");
        log.warn("ConstraintViolation: {}", msg);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, msg));
    }

    /** The parameter's own name, never the Java method it belongs to ("getAllEvents.size" -> "size"). */
    static String parameterName(jakarta.validation.ConstraintViolation<?> v) {
        jakarta.validation.Path path = v.getPropertyPath();
        if (path == null) return "parameter";
        String name = null;
        java.util.Iterator<jakarta.validation.Path.Node> nodes = path.iterator();
        if (nodes != null) {
            while (nodes.hasNext()) name = nodes.next().getName();
        }
        if (name == null) {
            String text = String.valueOf(path);
            name = text.substring(text.lastIndexOf('.') + 1);
        }
        return name.isBlank() ? "parameter" : name;
    }

    /**
     * Spring's {@link ResponseStatusException} extends RuntimeException, so
     * without this handler it would be swallowed by the {@code RuntimeException}
     * catch-all below and surface as a sanitised 500. Honour the embedded
     * status / reason instead. Prefer typed exceptions at throw sites; this
     * is a defence-in-depth net for Spring's own / library code.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Void>> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        if (status == null) status = HttpStatus.INTERNAL_SERVER_ERROR;
        String reason = ex.getReason() == null ? status.getReasonPhrase() : ex.getReason();
        log.warn("ResponseStatusException status={} reason={}", status.value(), reason);
        return ResponseEntity.status(status).body(ApiResult.error(status, reason));
    }

    /**
     * Catch-all for any RuntimeException that did NOT match a typed handler
     * above. Pre-refactor this returned 400 with the raw exception message,
     * which (a) misclassified genuine server bugs as client errors, (b) sniffed
     * the message string for "not found" to upgrade to 404 — fragile across
     * wording changes, and (c) leaked internal exception detail to whoever
     * called the API. Now returns 500 with a generic message; the real cause
     * is logged at ERROR with a stack trace so operators can still debug.
     *
     * <p>If you're hitting this handler from a legitimate 4xx case, introduce
     * a typed exception ({@link NotFoundException}, {@link BadRequestException},
     * {@link ConflictException}, {@link ForbiddenException}) at the throw site
     * rather than widening this fallback.
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiResult<Void>> handleRuntime(RuntimeException ex) {
        log.error("Unhandled RuntimeException — returning 500 to client", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResult.error(HttpStatus.INTERNAL_SERVER_ERROR,
                        "An unexpected error occurred. Please try again."));
    }
}
