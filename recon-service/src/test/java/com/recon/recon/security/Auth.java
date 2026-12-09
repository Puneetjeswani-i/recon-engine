package com.recon.recon.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.Arrays;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;

/** For MockMvc tests: act as a user with these roles, without logging in (the token's checks are skipped). */
public final class Auth {

    private Auth() {
    }

    public static JwtRequestPostProcessor as(long userId, Role... roles) {
        return jwt().jwt(j -> j.subject(Long.toString(userId)).claim(TokenService.USERNAME_CLAIM, "user" + userId))
                .authorities(Arrays.stream(roles).map(r -> new SimpleGrantedAuthority(r.authority())).toArray(SimpleGrantedAuthority[]::new));
    }

    public static JwtRequestPostProcessor maker() {
        return as(1, Role.OPS_MAKER);
    }
}
