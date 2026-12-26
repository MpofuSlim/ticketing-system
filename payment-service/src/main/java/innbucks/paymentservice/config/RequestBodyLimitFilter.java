package innbucks.paymentservice.config;

import innbucks.paymentservice.exception.RequestBodyTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Bounds every request body before anything reads it, answering {@code 413} in
 * the envelope the api-gateway uses for the same refusal.
 *
 * <ul>
 *   <li><b>The two partner webhooks</b> ({@link #WEBHOOK_PATHS}) take at most
 *       {@link #WEBHOOK_MAX_BYTES}. They need no sign-in and are read whole as
 *       text whatever their content type; a real update is under 2 KB.</li>
 *   <li><b>Everything else</b> takes {@link #MAX_BYTES}: the largest body a
 *       client sends here is a few hundred bytes, and this service takes no
 *       upload.</li>
 * </ul>
 *
 * <p>A declared {@code Content-Length} over the limit is refused before a byte
 * is read. A body with no declared length is counted while it is read, by the
 * controllers and by {@code IdempotencyFilter}, which copies the whole body. (A
 * form with no declared length is read by the container itself, which stops at
 * its own 2 MB.) The api-gateway applies the same limits first
 * ({@code JsonBodySizeLimitWebFilter}); this is the service's own.
 */
@Configuration
@Slf4j
public class RequestBodyLimitFilter {

    public static final long MAX_BYTES = 1024L * 1024L;
    public static final long WEBHOOK_MAX_BYTES = 64L * 1024L;

    static final List<String> WEBHOOK_PATHS = List.of("/payments/ecocash/notify", "/payments/paynow/result");

    public static final String CODE = "413 PAYLOAD_TOO_LARGE";
    public static final String MESSAGE = "The request body is too large.";
    public static final String ERROR_CODE = "request_too_large";

    @Bean
    public FilterRegistrationBean<OncePerRequestFilter> requestBodyLimitFilterRegistration() {
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(new Limit());
        // After the correlation id and the access log, so a 413 has both; before
        // Spring Security (-100) and IdempotencyFilter, so nothing in the chain
        // reads an unbounded body.
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        reg.addUrlPatterns("/*");
        return reg;
    }

    /** The filter itself; package-visible for tests. */
    static final class Limit extends OncePerRequestFilter {

        /** Matched decoded, as the router matches them, so no other spelling of the path gets the larger limit. */
        private static final List<PathPattern> WEBHOOKS = WEBHOOK_PATHS.stream()
                .map(PathPatternParser.defaultInstance::parse).toList();

        static long limitFor(HttpServletRequest request) {
            PathContainer path = ServletRequestPathUtils.parse(request).pathWithinApplication();
            return WEBHOOKS.stream().anyMatch(webhook -> webhook.matches(path)) ? WEBHOOK_MAX_BYTES : MAX_BYTES;
        }

        @Override
        protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                        @NonNull FilterChain chain) throws ServletException, IOException {
            long limit = limitFor(request);
            long declared = request.getContentLengthLong();
            if (declared > limit) {
                log.info("Request body refused: declared {} bytes, limit {}", declared, limit);
                write(response, limit);
                return;
            }
            if (declared >= 0) {
                // The container delivers no more than a declared length.
                chain.doFilter(request, response);
                return;
            }
            try {
                chain.doFilter(new Counted(request, limit), response);
            } catch (IOException | ServletException | RuntimeException e) {
                if (RequestBodyTooLargeException.in(e) != null && !response.isCommitted()) {
                    log.info("Request body refused: more than {} bytes with no declared length", limit);
                    response.resetBuffer();
                    write(response, limit);
                    return;
                }
                throw e;
            }
        }

        private static void write(HttpServletResponse response, long limit) throws IOException {
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            response.setHeader("Connection", "close");
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"code\":\"" + CODE + "\",\"message\":\"" + MESSAGE
                    + "\",\"data\":{\"errorCode\":\"" + ERROR_CODE + "\",\"maxBytes\":" + limit + "}}");
        }
    }

    /** A request whose body stream throws past {@code maxBytes}. */
    static final class Counted extends HttpServletRequestWrapper {

        private final long maxBytes;
        private CountingStream stream;
        private BufferedReader reader;

        Counted(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                stream = new CountingStream(super.getInputStream(), maxBytes);
            }
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (reader == null) {
                String encoding = getCharacterEncoding();
                Charset charset = encoding == null ? StandardCharsets.ISO_8859_1 : Charset.forName(encoding);
                reader = new BufferedReader(new InputStreamReader(getInputStream(), charset));
            }
            return reader;
        }
    }

    /** Counts bytes read and throws {@link RequestBodyTooLargeException} past the limit. */
    static final class CountingStream extends ServletInputStream {

        private final ServletInputStream in;
        private final long maxBytes;
        private long count;

        CountingStream(ServletInputStream in, long maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        private void add(long n) throws RequestBodyTooLargeException {
            if (n > 0) {
                count += n;
                if (count > maxBytes) {
                    throw new RequestBodyTooLargeException(maxBytes);
                }
            }
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                add(1);
            }
            return b;
        }

        @Override
        public int read(byte @NonNull [] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            add(n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = in.skip(n);
            add(skipped);
            return skipped;
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }

        @Override
        public int available() throws IOException {
            return in.available();
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
