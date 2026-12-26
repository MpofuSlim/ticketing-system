package com.innbucks.seatservice.exception;

import com.innbucks.seatservice.config.RequestNumberBounds;
import com.innbucks.seatservice.config.RequestNumberJacksonConfig.NumberOutOfRangeException;
import com.innbucks.seatservice.dto.ApiResult;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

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
        return validationFailed(fields);
    }

    private static ResponseEntity<ApiResult<Map<String, String>>> validationFailed(Map<String, String> fields) {
        return ResponseEntity.badRequest().body(ApiResult.<Map<String, String>>builder()
                .code("400 BAD_REQUEST")
                .message("Validation failed")
                .data(fields)
                .build());
    }

    /**
     * A body that can't be read into the request: a malformed id, a word where a
     * number goes, a number outside {@link RequestNumberBounds}, broken JSON, no
     * body at all. It used to reach the catch-all, a 500 for the caller's own
     * mistake. Same shape as bean validation, keyed by the field's path
     * ({@code addOns[1].price}), or {@code body} when it is about the whole of it.
     *
     * <p>Neither the body nor the exception's message is logged or returned:
     * Jackson quotes what was sent.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleUnreadable(HttpMessageNotReadableException ex) {
        String field = "body";
        String problem = ex.getCause() == null
                ? "A request body is required." : "The request body is not valid JSON.";
        if (ex.getCause() instanceof JacksonException unread) {
            String path = path(unread);
            if (!path.isEmpty()) {
                field = path;
                problem = unread instanceof NumberOutOfRangeException ? RequestNumberBounds.MESSAGE
                        : expectation(unread instanceof MismatchedInputException m ? m.getTargetType() : null);
            } else if (unread instanceof MismatchedInputException) {
                problem = "The request body must be a single JSON object.";
            }
        }
        log.warn("Unreadable request body field={} cause={}", field,
                ex.getMostSpecificCause().getClass().getSimpleName());
        return validationFailed(Map.of(field, problem));
    }

    /**
     * A path variable or query parameter of the wrong type
     * ({@code GET /seat-categories/not-an-id}): 400 keyed by its name, not the
     * catch-all's 500. The value sent is neither logged nor returned.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleArgumentTypeMismatch(
            MethodArgumentTypeMismatchException ex) {
        log.warn("Parameter type mismatch param={}", ex.getName());
        return validationFailed(Map.of(ex.getName(), expectation(ex.getRequiredType())));
    }

    /** {@code addOns[1].price}: dotted properties, bracketed indexes, as bean validation writes them. */
    private static String path(JacksonException ex) {
        StringBuilder out = new StringBuilder();
        for (JacksonException.Reference step : ex.getPath()) {
            if (step.getPropertyName() != null) {
                out.append(out.isEmpty() ? "" : ".").append(step.getPropertyName());
            } else if (step.getIndex() >= 0) {
                out.append('[').append(step.getIndex()).append(']');
            }
        }
        return out.toString();
    }

    /** What a value of {@code type} must look like, for a person. */
    private static String expectation(Class<?> type) {
        if (UUID.class.equals(type)) {
            return "Must be a valid UUID.";
        }
        if (type != null && (Number.class.isAssignableFrom(type) || int.class.equals(type) || long.class.equals(type))) {
            return "Must be a number.";
        }
        return "Invalid value.";
    }

    /**
     * A value its column can't hold (SQLSTATE class 22: a text too long, a number
     * too large) is the caller's to fix, so 400. Every other integrity failure is
     * still the catch-all's 500.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResult<Void>> handleDataIntegrity(DataIntegrityViolationException ex) {
        if (ex.getMostSpecificCause() instanceof SQLException sql
                && sql.getSQLState() != null && sql.getSQLState().startsWith("22")) {
            log.warn("A value in the request does not fit its column sqlState={}", sql.getSQLState());
            return ResponseEntity.badRequest().body(ApiResult.error(HttpStatus.BAD_REQUEST,
                    "Something in this request is too long or too large to save. Shorten the text or check the "
                            + "amounts, then try again."));
        }
        return handleRuntime(ex);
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
        String name = null;
        for (jakarta.validation.Path.Node node : v.getPropertyPath()) {
            name = node.getName();
        }
        return name == null || name.isBlank() ? "parameter" : name;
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
