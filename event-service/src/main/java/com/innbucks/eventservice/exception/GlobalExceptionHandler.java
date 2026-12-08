package com.innbucks.eventservice.exception;

import com.innbucks.eventservice.dto.ApiResult;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    // Let Spring Security's entry point / access-denied handler deal with auth failures;
    // rethrow so they aren't downgraded to 400 by the generic RuntimeException handler below.
    @ExceptionHandler(AuthenticationException.class)
    public void handleAuthentication(AuthenticationException ex) throws AuthenticationException {
        throw ex;
    }

    @ExceptionHandler(AccessDeniedException.class)
    public void handleAccessDenied(AccessDeniedException ex) throws AccessDeniedException {
        throw ex;
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiResult<Void>> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        log.warn("Optimistic lock conflict: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResult.error(HttpStatus.CONFLICT,
                        "Event was modified by another request. Please refetch and retry."));
    }

    // Banner / multipart payload exceeded the configured size. Returns 413 with
    // the actual byte limit so the client can show a real error and retry with
    // a smaller image instead of seeing a generic "Failed to parse multipart".
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResult<Void>> handleMaxUpload(MaxUploadSizeExceededException ex) {
        log.warn("Multipart payload too large: maxBytes={}", ex.getMaxUploadSize());
        long maxMb = Math.max(1, ex.getMaxUploadSize() / (1024 * 1024));
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResult.error(HttpStatus.PAYLOAD_TOO_LARGE,
                        "Banner image is too large. Maximum allowed size is " + maxMb + " MB."));
    }

    // Catches every other multipart parse failure (truncated upload, broken
    // boundary, client disconnect mid-stream). Surfaces as 400 with a clear
    // message instead of falling into the generic RuntimeException handler.
    // Logs the full cause chain so the underlying reason (boundary mismatch,
    // EOF, malformed Content-Type) is visible in server logs — the wrapper
    // message alone is "Failed to parse multipart servlet request" which is
    // useless for diagnosis.
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiResult<Void>> handleMultipart(MultipartException ex) {
        StringBuilder chain = new StringBuilder(ex.getClass().getSimpleName())
                .append(": ").append(ex.getMessage());
        Throwable cause = ex.getCause();
        while (cause != null) {
            chain.append(" -> ").append(cause.getClass().getSimpleName())
                 .append(": ").append(cause.getMessage());
            cause = cause.getCause();
        }
        log.warn("Multipart parse failed [{}]", chain);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        "Could not read the uploaded file. Please retry the upload."));
    }

    /** A refusal with a domain code — see {@link ApiProblemException}. */
    @ExceptionHandler(ApiProblemException.class)
    public ResponseEntity<ApiResult<Map<String, Object>>> handleApiProblem(ApiProblemException ex) {
        log.warn("ApiProblem status={} errorCode={}", ex.getStatus().value(), ex.getErrorCode());
        return ResponseEntity.status(ex.getStatus())
                .body(ApiResult.of(ex.getStatus(), ex.getMessage(), ex.data()));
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
    public ResponseEntity<ApiResult<Void>> handleConflict(ConflictException ex) {
        log.warn("Conflict: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResult.error(HttpStatus.CONFLICT, ex.getMessage()));
    }

    /**
     * 503, not the RuntimeException catch-all's 500: the request is well-formed
     * and the server is healthy — a dependency needed to validate it could not
     * be reached, and retrying unchanged is the correct client behaviour.
     */
    @ExceptionHandler(ServiceUnavailableException.class)
    public ResponseEntity<ApiResult<Void>> handleServiceUnavailable(ServiceUnavailableException ex) {
        log.warn("Service unavailable: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResult.error(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage()));
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiResult<Void>> handleForbidden(ForbiddenException ex) {
        log.warn("Forbidden: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResult.error(HttpStatus.FORBIDDEN, ex.getMessage()));
    }

    /**
     * Class-level {@code @Validated} + {@code @Min}/{@code @Max} on
     * {@code @RequestParam} pagination params fires this exception when a
     * client sends, e.g. {@code size=999999}. Without the handler it would
     * fall to the RuntimeException catch-all and return a sanitised 500 —
     * a 400 with the violation message is the honest answer.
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
     * Type-conversion failure when a {@code @RequestParam} / {@code @PathVariable}
     * value can't bind to its target Java type (e.g. {@code organizerUuid=not-a-uuid}
     * for a {@code UUID} param). Spring throws {@link MethodArgumentTypeMismatchException}
     * which extends RuntimeException, so without this handler it would fall to
     * the generic 500 catch-all below. The honest answer for a malformed input
     * is 400 with the parameter name, not 500.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResult<Void>> handleArgumentTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String requiredType = ex.getRequiredType() == null ? "value" : ex.getRequiredType().getSimpleName();
        String msg = "Parameter '" + ex.getName() + "' must be a valid " + requiredType;
        log.warn("Parameter type mismatch param={} requiredType={} value={}", ex.getName(), requiredType, ex.getValue());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResult.error(HttpStatus.BAD_REQUEST, msg));
    }

    /**
     * Spring's {@link ResponseStatusException} extends RuntimeException, so
     * without this handler it would be swallowed by the {@code RuntimeException}
     * catch-all below and surface as a sanitised 500. Honour the embedded
     * status / reason instead. Prefer the typed exceptions above at throw sites;
     * this is a defence-in-depth net for Spring's own / library code.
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
     * which (a) misclassified genuine server bugs (DataIntegrityViolationException,
     * NullPointerException, …) as client errors, (b) sniffed the message string
     * for "not found" to upgrade to 404 — fragile across wording changes, and
     * (c) leaked internal exception detail to whoever called the API. Now
     * returns 500 with a generic message; the real cause is logged at ERROR
     * with a stack trace so operators can still debug, but the client never
     * sees it.
     *
     * <p>If you're hitting this handler from a legitimate 4xx case, introduce
     * a typed exception ({@link NotFoundException}, {@link BadRequestException},
     * {@link ConflictException}, {@link ForbiddenException}) at the throw site
     * rather than widening this fallback.
     */
    /** The 400 for a date-time in a request body that is not a full date and time. */
    public static final String INVALID_DATE_TIME_MESSAGE =
            "A date or time in the request is not valid. Send it like 2026-11-14T10:00:00.";
    public static final String UNREADABLE_BODY_MESSAGE = "The request body is not valid JSON.";

    /**
     * A body (or a multipart JSON part) the converter could not read. It used
     * to fall to the RuntimeException catch-all below and answer 500 "An
     * unexpected error occurred", so a date-only {@code startDateTime} read as
     * a server fault. The date-time deserializers let the parse exception
     * through, so a date is told apart by its cause; the message never echoes
     * the value or Jackson's own text (which names internal types).
     */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Void>> handleUnreadable(
            org.springframework.http.converter.HttpMessageNotReadableException ex) {
        boolean badDate = false;
        Throwable deepest = ex;
        Throwable next = ex.getCause();
        while (next != null && next != deepest && !badDate) {
            badDate = next instanceof java.time.format.DateTimeParseException;
            deepest = next;
            next = next.getCause();
        }
        log.warn("Unreadable request body badDate={} type={}", badDate, deepest.getClass().getSimpleName());
        return ResponseEntity.badRequest()
                .body(ApiResult.error(HttpStatus.BAD_REQUEST,
                        badDate ? INVALID_DATE_TIME_MESSAGE : UNREADABLE_BODY_MESSAGE));
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiResult<Void>> handleRuntime(RuntimeException ex) {
        log.error("Unhandled RuntimeException — returning 500 to client", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResult.error(HttpStatus.INTERNAL_SERVER_ERROR,
                        "An unexpected error occurred. Please try again."));
    }

    /**
     * @Valid bean-validation failures on @RequestBody. Field-level messages
     * land in data so the frontend can highlight the specific bad input.
     * Aligned to 400 BAD_REQUEST + ApiResult envelope across the API; the
     * previous 422 response was technically more REST-correct but forced the
     * frontend to special-case event-service.
     */
    @ExceptionHandler(FieldErrorsException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleFieldErrors(FieldErrorsException ex) {
        log.warn("Validation failed (service rules) fields={}", ex.getErrors().keySet());
        return ResponseEntity.badRequest().body(ApiResult.<Map<String, String>>builder()
                .code("400 BAD_REQUEST")
                .message("Validation failed")
                .data(ex.getErrors())
                .build());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Map<String, String>>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .collect(Collectors.toMap(
                        FieldError::getField,
                        fe -> fe.getDefaultMessage() != null ? fe.getDefaultMessage() : "Invalid value",
                        (a, b) -> a,
                        java.util.LinkedHashMap::new
                ));
        log.warn("Validation failed (request body) fields={}", fieldErrors);
        return ResponseEntity.badRequest().body(ApiResult.<Map<String, String>>builder()
                .code("400 BAD_REQUEST")
                .message("Validation failed")
                .data(fieldErrors)
                .build());
    }
}
