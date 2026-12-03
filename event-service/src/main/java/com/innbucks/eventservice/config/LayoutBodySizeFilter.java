package com.innbucks.eventservice.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Caps a seating-layout write's body at {@link #MAX_BYTES} (TIC-33). A JSON body
 * has no size limit of its own here (the multipart limit covers banners only),
 * and a layout's counts are bounded by {@link com.innbucks.eventservice.seating.LayoutValidator}
 * only after the whole body has been read into memory. A declared length over
 * the cap is a 413 before anything is read; a body sent without a length is
 * cut off at the cap, and Jackson then fails it as unreadable (400).
 *
 * <p>5 MB is several times a 150,000-seat stadium in the compact row form.
 */
@Component
public class LayoutBodySizeFilter extends OncePerRequestFilter {

    public static final long MAX_BYTES = 5L * 1024 * 1024;

    static final String TOO_LARGE = "{\"code\":\"413 PAYLOAD_TOO_LARGE\","
            + "\"message\":\"The map is too large. Send at most 5 MB.\",\"data\":null}";

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();
        boolean write = HttpMethod.POST.matches(method) || HttpMethod.PUT.matches(method)
                || HttpMethod.PATCH.matches(method);
        // An image upload (TIC-2) or a section's view photo (TIC-145) is
        // multipart, bounded by the multipart limit (10 MB a file) and the
        // image processor's own checks.
        return !write || path == null || !path.startsWith("/seating-layouts") || path.endsWith("/image")
                || path.endsWith("/view-photo");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BYTES) {
            response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            response.setContentType("application/json");
            response.getWriter().write(TOO_LARGE);
            return;
        }
        chain.doFilter(declared >= 0 ? request : new Capped(request), response);
    }

    /** A body with no declared length, read up to the cap and no further. */
    static final class Capped extends HttpServletRequestWrapper {
        Capped(HttpServletRequest request) {
            super(request);
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            ServletInputStream in = super.getInputStream();
            return new ServletInputStream() {
                private long read;

                @Override
                public int read() throws IOException {
                    if (read >= MAX_BYTES) {
                        throw new IOException("Layout body over " + MAX_BYTES + " bytes");
                    }
                    int b = in.read();
                    if (b >= 0) {
                        read++;
                    }
                    return b;
                }

                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    if (read >= MAX_BYTES) {
                        throw new IOException("Layout body over " + MAX_BYTES + " bytes");
                    }
                    int n = in.read(buffer, offset, (int) Math.min(length, MAX_BYTES - read));
                    if (n > 0) {
                        read += n;
                    }
                    return n;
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
            };
        }
    }
}
