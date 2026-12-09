package com.recon.recon.security;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param jwtSecret  HMAC key for signing tokens, at least 32 bytes. Comes from the environment (RECON_JWT_SECRET)
 *                   outside local dev and tests; anyone who has it can mint any token.
 * @param tokenTtl   how long a token is valid
 * @param devUsers   local profile only: users created at startup if there are none yet
 */
@ConfigurationProperties("recon.security")
public record SecurityProperties(String jwtSecret, Duration tokenTtl, List<DevUser> devUsers) {

    public SecurityProperties {
        if (tokenTtl == null) tokenTtl = Duration.ofHours(1);
        if (devUsers == null) devUsers = List.of();
    }

    public record DevUser(String username, String password, List<Role> roles) {
    }
}
