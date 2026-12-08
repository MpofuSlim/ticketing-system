package com.innbucks.userservice.devicesecurity;

import jakarta.servlet.http.HttpServletRequest;

/** Reading the request the way every DTX endpoint must agree on. */
public final class DeviceSecurityRequests {

    public static final String DEVICE_HEADER = "x-device-id";
    public static final String APP_CHECK_HEADER = "x-innbucks-app-check";

    private DeviceSecurityRequests() {
    }

    /**
     * The caller's address as the host nginx saw it: {@code X-Real-IP}, parsed as
     * a literal ({@link com.innbucks.userservice.security.ClientAddress}), else the
     * remote address (FC-86, 2026-12-08). It used to be the left-most
     * {@code X-Forwarded-For}, which nginx overwrites and the gateway strips, so
     * every call was recorded as the gateway pod.
     *
     * <p>For an app-facing call that is the BROKER's address, not the phone's: the
     * phone's address the broker sends (§6.2) never survives nginx. So the device
     * OTP per-address ceiling is still ONE allowance for every customer behind a
     * broker ({@code DEVICE_SECURITY_OTP_PER_IP_HOURLY}, 300 in cell.zw.env); only
     * its key moved from the gateway pod (which changed at every gateway restart)
     * to the broker's address.
     */
    public static String clientIp(HttpServletRequest request) {
        // FC-86: nginx's X-Real-IP as a literal (ClientAddress), never X-Forwarded-For,
        // which the gateway strips: every caller used to be recorded as the gateway pod.
        return com.innbucks.userservice.security.ClientAddress.forAudit(request);
    }

    public static DeviceSignInService.RequestMeta meta(HttpServletRequest request) {
        return new DeviceSignInService.RequestMeta(clientIp(request), request.getHeader(DEVICE_HEADER),
                request.getHeader(APP_CHECK_HEADER), request.getHeader("User-Agent"));
    }
}
