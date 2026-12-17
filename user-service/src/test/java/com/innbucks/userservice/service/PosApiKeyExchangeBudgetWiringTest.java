package com.innbucks.userservice.service;

import com.innbucks.userservice.dto.ApiResult;
import com.innbucks.userservice.dto.PosApiKeyDTOs;
import com.innbucks.userservice.entity.PosApiKey;
import com.innbucks.userservice.exception.GlobalExceptionHandler;
import com.innbucks.userservice.exception.PosApiKeyException;
import com.innbucks.userservice.integration.LoyaltyServiceClient;
import com.innbucks.userservice.repository.PosApiKeyRepository;
import com.innbucks.userservice.security.JwtUtil;
import com.innbucks.userservice.security.TokenVersionPublisher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Where the exchange asks {@link PosKeyExchangeBudget}: only for a key that is
 * known, live and called from an allowed address; a refusal (enforce only) is a
 * 429 {@code pos_key_rate_limited} with {@code Retry-After}, and no token is
 * minted; watch lets every exchange through.
 */
class PosApiKeyExchangeBudgetWiringTest {

    private static final String RAW = "ibpos_budget-test-key";
    private static final String ALLOWED_IP = "196.27.104.10";

    private final PosApiKeyRepository keys = mock(PosApiKeyRepository.class);
    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final PosKeyExchangeBudget budget = mock(PosKeyExchangeBudget.class);
    private final UUID merchantId = UUID.randomUUID();
    private final PosApiKey key = PosApiKey.builder()
            .id(UUID.randomUUID())
            .name("GAAP cloud")
            .keyPrefix("ibpos_budget")
            .keyHash(PosApiKeyService.sha256(RAW))
            .merchantId(merchantId)
            .allowedIps(ALLOWED_IP)
            .createdBy("admin@innbucks.co.zw")
            .createdAt(LocalDateTime.now(ZoneOffset.UTC))
            .build();

    private PosApiKeyService service() {
        when(jwtUtil.accessTokenTtlMillis()).thenReturn(900_000L);
        when(keys.findByKeyHash(PosApiKeyService.sha256(RAW))).thenReturn(Optional.of(key));
        PosApiKeyService s = new PosApiKeyService(keys, mock(LoyaltyServiceClient.class), jwtUtil,
                mock(TokenVersionPublisher.class), mock(AuditService.class), mock(PlatformTransactionManager.class),
                new SimpleMeterRegistry(), "ZW", false);
        s.setExchangeBudget(budget);
        return s;
    }

    @Test
    void aBudgetRefusal_is429WithRetryAfter_andNoTokenIsMinted() {
        when(budget.claim(eq(key.getId()), any()))
                .thenReturn(new PosKeyExchangeBudget.Decision(PosKeyExchangeBudget.Outcome.REFUSED, 1260));
        PosApiKeyService service = service();

        assertThatThrownBy(() -> service.exchange(RAW, null, ALLOWED_IP))
                .isInstanceOfSatisfying(PosApiKeyException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.getErrorCode()).isEqualTo("pos_key_rate_limited");
                    ResponseEntity<ApiResult<Map<String, Object>>> resp =
                            new GlobalExceptionHandler().handlePosApiKey(e);
                    assertThat(resp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1260");
                    assertThat(resp.getBody().getData())
                            .containsEntry("errorCode", "pos_key_rate_limited")
                            .containsEntry("retryAfterSeconds", 1260L);
                });
        assertThat(org.mockito.Mockito.mockingDetails(jwtUtil).getInvocations())
                .noneMatch(i -> i.getMethod().getName().equals("generateToken"));
    }

    @Test
    void watch_wouldRefuse_stillIssuesTheToken() {
        when(budget.claim(eq(key.getId()), any()))
                .thenReturn(new PosKeyExchangeBudget.Decision(PosKeyExchangeBudget.Outcome.WOULD_REFUSE, 0));
        PosApiKeyDTOs.TokenResponse token = service().exchange(RAW, null, ALLOWED_IP);
        assertThat(token.merchantId()).isEqualTo(merchantId);
    }

    @Test
    void anUnknownKey_aRevokedKey_andAWrongAddress_neverTouchTheBudget() {
        PosApiKeyService service = service();
        assertThatThrownBy(() -> service.exchange("ibpos_nobody-has-this", null, ALLOWED_IP))
                .isInstanceOf(PosApiKeyException.class);
        assertThatThrownBy(() -> service.exchange(RAW, null, "203.0.113.7"))
                .isInstanceOf(PosApiKeyException.class);
        key.setRevokedAt(LocalDateTime.now(ZoneOffset.UTC));
        assertThatThrownBy(() -> service.exchange(RAW, null, ALLOWED_IP))
                .isInstanceOf(PosApiKeyException.class);
        verify(budget, never()).claim(any(), any());
    }

    @Test
    void theOtherRefusals_carryNoRetryAfter() {
        ResponseEntity<ApiResult<Map<String, Object>>> resp =
                new GlobalExceptionHandler().handlePosApiKey(PosApiKeyException.rejected());
        assertThat(resp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(resp.getBody().getData()).containsOnlyKeys("errorCode");
        assertThat(List.of(resp.getStatusCode())).containsExactly(HttpStatus.UNAUTHORIZED);
    }
}
