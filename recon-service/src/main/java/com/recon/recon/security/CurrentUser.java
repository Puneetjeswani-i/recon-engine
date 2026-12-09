package com.recon.recon.security;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The caller, taken from the VERIFIED token, never from the request body (a body could say anything).
 * Controllers take {@code @AuthenticationPrincipal Jwt jwt} and call {@link #of(Jwt)}.
 */
public record CurrentUser(long id, String username) {

    public static CurrentUser of(@AuthenticationPrincipal Jwt jwt) {
        return new CurrentUser(Long.parseLong(jwt.getSubject()), jwt.getClaimAsString(TokenService.USERNAME_CLAIM));
    }
}
