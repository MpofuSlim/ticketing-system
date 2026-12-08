package com.innbucks.userservice.integration;

import com.innbucks.userservice.testsupport.SessionRevocationItSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * FC-92: the per-address login and refresh caps count each client on its own
 * address (nginx's X-Real-IP). Before the fix both counted every caller under
 * the gateway pod's address, so one client spending the cap locked everyone
 * out: the second client's first attempt here answered 429.
 */
class LoginLimitPerRealIpPostgresIT extends SessionRevocationItSupport {

    @Value("${innbucks.auth-rate-limit.login.per-ip-max:20}") int loginPerIpMax;
    @Value("${innbucks.auth-rate-limit.refresh.per-ip-max:60}") int refreshPerIpMax;

    private static String address() {
        return "41." + (100 + java.util.concurrent.ThreadLocalRandom.current().nextInt(100)) + "."
                + java.util.concurrent.ThreadLocalRandom.current().nextInt(256) + "."
                + java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 255);
    }

    private ResultActions login(String ip) throws Exception {
        // A fresh unknown identifier each time, so only the per-address cap counts.
        return mockMvc.perform(post("/auth/login").header("X-Device-Id", DEVICE).header("X-Real-IP", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "identifier", "nobody-" + unique() + "@example.com", "password", "wrong-Pass-1"))));
    }

    private ResultActions refresh(String ip) throws Exception {
        return mockMvc.perform(post("/auth/refresh").header("X-Device-Id", DEVICE).header("X-Real-IP", ip)
                .header("Authorization", "Bearer not-a-token"));
    }

    @Test
    @DisplayName("one address spending the login cap does not lock another address out")
    void login_capIsPerAddress() throws Exception {
        String attacker = address();
        String someoneElse = address();
        for (int i = 0; i < loginPerIpMax; i++) {
            login(attacker).andExpect(status().isBadRequest());
        }
        login(attacker).andExpect(status().isTooManyRequests());

        login(someoneElse).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("one address spending the refresh cap does not stop another address renewing")
    void refresh_capIsPerAddress() throws Exception {
        String attacker = address();
        String someoneElse = address();
        for (int i = 0; i < refreshPerIpMax; i++) {
            refresh(attacker).andExpect(result -> {
                if (result.getResponse().getStatus() == 429) {
                    throw new AssertionError("429 before the cap");
                }
            });
        }
        refresh(attacker).andExpect(status().isTooManyRequests());

        refresh(someoneElse).andExpect(result -> {
            if (result.getResponse().getStatus() == 429) {
                throw new AssertionError("another address was locked out by the first");
            }
        });
    }
}
