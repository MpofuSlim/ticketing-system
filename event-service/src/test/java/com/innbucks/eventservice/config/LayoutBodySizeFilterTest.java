package com.innbucks.eventservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A seating-layout write is capped at 5 MB (TIC-33); nothing else is touched. */
class LayoutBodySizeFilterTest {

    private final LayoutBodySizeFilter filter = new LayoutBodySizeFilter();

    @Test
    void aDeclaredBodyOverTheCap_is413_beforeAnythingIsRead() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/seating-layouts");
        request.setContent(new byte[(int) LayoutBodySizeFilter.MAX_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("413 PAYLOAD_TOO_LARGE");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void aBodyUnderTheCap_passes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/seating-layouts/x/versions/1");
        request.setContent("{}".getBytes());
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isSameAs(request);
    }

    @Test
    void otherPathsAndReads_areUntouched() throws Exception {
        MockHttpServletRequest banner = new MockHttpServletRequest("POST", "/events/x/banner");
        banner.setContent(new byte[(int) LayoutBodySizeFilter.MAX_BYTES + 1]);
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(banner, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(banner);

        MockHttpServletRequest photo = new MockHttpServletRequest("POST",
                "/seating-layouts/x/versions/1/sections/N1/view-photo");
        photo.setContent(new byte[(int) LayoutBodySizeFilter.MAX_BYTES + 1]);
        MockFilterChain photoChain = new MockFilterChain();
        filter.doFilter(photo, new MockHttpServletResponse(), photoChain);
        assertThat(photoChain.getRequest()).isSameAs(photo);

        MockHttpServletRequest read = new MockHttpServletRequest("GET", "/seating-layouts/x");
        MockFilterChain readChain = new MockFilterChain();
        filter.doFilter(read, new MockHttpServletResponse(), readChain);
        assertThat(readChain.getRequest()).isSameAs(read);
    }

    @Test
    void aBodyWithNoDeclaredLength_isCutOffAtTheCap() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/seating-layouts");
        request.setContent(new byte[(int) LayoutBodySizeFilter.MAX_BYTES + 10]);
        LayoutBodySizeFilter.Capped capped = new LayoutBodySizeFilter.Capped(request);

        InputStream in = capped.getInputStream();
        byte[] buffer = new byte[64 * 1024];
        assertThatThrownBy(() -> {
            while (in.read(buffer) >= 0) {
                // read until the cap stops it
            }
        }).isInstanceOf(IOException.class);
    }
}
