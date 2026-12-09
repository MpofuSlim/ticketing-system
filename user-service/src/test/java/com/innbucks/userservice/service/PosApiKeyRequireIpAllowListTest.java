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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@code pos-keys.require-ip-allow-list}: when on, a NEW key must name at least
 * one allowed address (a {@code /0} range does not count). Off, issuing is as
 * before. Either way, a key issued without an allow-list keeps exchanging.
 */
class PosApiKeyRequireIpAllowListTest {

    private static final String GAAP_IP = "196.27.104.10";

    private final PosApiKeyRepository keys = mock(PosApiKeyRepository.class);
    private final LoyaltyServiceClient loyalty = mock(LoyaltyServiceClient.class);
    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private final AuditService audit = mock(AuditService.class);
    private final UUID merchantId = UUID.randomUUID();

    private PosApiKeyService service(boolean requireIpAllowList) {
        when(jwtUtil.accessTokenTtlMillis()).thenReturn(900_000L);
        return new PosApiKeyService(keys, loyalty, jwtUtil, mock(TokenVersionPublisher.class), audit,
                mock(PlatformTransactionManager.class), new SimpleMeterRegistry(), "ZW", requireIpAllowList);
    }

    private PosApiKeyDTOs.CreateRequest request(List<String> allowedIps) {
        return new PosApiKeyDTOs.CreateRequest("GAAP cloud", merchantId, null, allowedIps);
    }

    @Test
    void switchedOn_aKeyWithNoAddresses_isRefused_beforeAnythingIsLookedUpOrWritten() {
        PosApiKeyService service = service(true);
        for (List<String> none : Arrays.<List<String>>asList(null, List.of(), List.of("  "))) {
            assertThatThrownBy(() -> service.create(request(none), "admin@innbucks.co.zw", null))
                    .isInstanceOfSatisfying(PosApiKeyException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(e.getErrorCode()).isEqualTo("pos_key_ip_allow_list_required");
                        assertThat(e.getField()).isEqualTo("allowedIps");
                    });
        }
        verifyNoInteractions(loyalty);
        verify(keys, never()).saveAndFlush(any());
    }

    @Test
    void switchedOn_aRangeThatAllowsEveryAddress_doesNotCount() {
        PosApiKeyService service = service(true);
        for (List<String> everyone : List.of(List.of("0.0.0.0/0"), List.of("::/0"),
                List.of(GAAP_IP, "0.0.0.0/0"))) {
            assertThatThrownBy(() -> service.create(request(everyone), "admin@innbucks.co.zw", null))
                    .isInstanceOfSatisfying(PosApiKeyException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo("pos_key_ip_allow_list_required"));
        }
        verify(keys, never()).saveAndFlush(any());
    }

    @Test
    void switchedOn_aKeyWithAnAddress_isIssued() {
        PosApiKeyDTOs.Created created = service(true)
                .create(request(List.of(GAAP_IP, "41.190.32.0/24")), "admin@innbucks.co.zw", null);
        assertThat(created.allowedIps()).containsExactly(GAAP_IP, "41.190.32.0/24");
        verify(keys).saveAndFlush(any());
    }

    @Test
    void switchedOff_aKeyWithNoAddresses_isIssuedAsBefore() {
        PosApiKeyDTOs.Created created = service(false).create(request(null), "admin@innbucks.co.zw", null);
        assertThat(created.allowedIps()).isEmpty();
        verify(keys).saveAndFlush(any());
    }

    @Test
    void switchedOn_aBadAddress_isStillTheBadAddressRefusal() {
        assertThatThrownBy(() -> service(true).create(request(List.of("gaap.example.com")), "admin", null))
                .isInstanceOfSatisfying(PosApiKeyException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("pos_key_bad_ip"));
    }

    @Test
    void switchedOn_aKeyIssuedWithoutAnAllowList_stillExchanges_fromAnyAddress() {
        PosApiKey existing = PosApiKey.builder()
                .id(UUID.randomUUID())
                .name("issued before the switch")
                .keyPrefix("ibpos_abcdef")
                .keyHash(PosApiKeyService.sha256("ibpos_existing-key"))
                .merchantId(merchantId)
                .allowedIps(null)
                .createdBy("admin@innbucks.co.zw")
                .createdAt(LocalDateTime.now(ZoneOffset.UTC))
                .build();
        when(keys.findByKeyHash(PosApiKeyService.sha256("ibpos_existing-key"))).thenReturn(Optional.of(existing));

        PosApiKeyDTOs.TokenResponse token = service(true).exchange("ibpos_existing-key", null, "203.0.113.7");
        assertThat(token.merchantId()).isEqualTo(merchantId);
    }

    @Test
    void theRefusal_rendersTheFieldInData() {
        ResponseEntity<ApiResult<Map<String, String>>> resp = new GlobalExceptionHandler().handlePosApiKey(
                PosApiKeyException.badRequest("pos_key_ip_allow_list_required",
                        PosApiKeyService.IP_ALLOW_LIST_REQUIRED_MESSAGE, "allowedIps"));
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getData())
                .containsExactly(Map.entry("errorCode", "pos_key_ip_allow_list_required"),
                        Map.entry("field", "allowedIps"));
        // Every other POS refusal keeps its one-key data.
        assertThat(new GlobalExceptionHandler().handlePosApiKey(PosApiKeyException.rejected()).getBody().getData())
                .containsOnlyKeys("errorCode");
    }
}
