package com.innbucks.bookingservice.config;

import com.innbucks.bookingservice.security.JwtFilter;
import com.innbucks.bookingservice.security.JwtUtil;
import com.innbucks.bookingservice.security.MetricsScrapeAuthFilter;
import com.innbucks.bookingservice.security.RevokedTokenDenylist;
import com.innbucks.bookingservice.security.TokenVersionStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * This service remembers nothing about a caller between requests: every request
 * carries its own token. So a request the security chain refuses leaves no
 * server session behind either. Spring Security's default is to open one and
 * keep the refused request in it, to replay after a form sign-in that no
 * service here has.
 *
 * <p>Through the real {@link SecurityConfig}, whose
 * {@code SessionCreationPolicy.STATELESS} is what this pins. Every service that
 * owns a security chain has the same test.
 */
@SpringJUnitWebConfig(NoServerSessionTest.Ctx.class)
class NoServerSessionTest {

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import(SecurityConfig.class)
    static class Ctx {
        @Bean JwtFilter jwtFilter() {
            return new JwtFilter(mock(JwtUtil.class), mock(RevokedTokenDenylist.class), mock(TokenVersionStore.class));
        }
        @Bean MetricsScrapeAuthFilter metricsScrapeAuthFilter() { return new MetricsScrapeAuthFilter(""); }
    }

    @Autowired WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void aRefusedFormPost_leavesNoSession() throws Exception {
        MvcResult refused = mvc.perform(post("/bookings/box-office")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("name", "Tendai"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertThat(refused.getRequest().getSession(false)).isNull();
    }

    @Test
    void aRefusedGet_leavesNoSession() throws Exception {
        MvcResult refused = mvc.perform(get("/bookings/my"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertThat(refused.getRequest().getSession(false)).isNull();
    }
}
