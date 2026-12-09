package com.recon.recon.security;

import java.util.EnumSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Local development only: with an empty users table, create the users listed in application-local.yml. */
@Configuration
@Profile("local")
class DevUsers {

    private static final Logger log = LoggerFactory.getLogger(DevUsers.class);

    @Bean
    ApplicationRunner createDevUsers(UserRepository users, PasswordEncoder passwords, SecurityProperties props) {
        return args -> {
            if (users.count() > 0) {
                return;
            }
            for (var u : props.devUsers()) {
                users.create(u.username(), passwords.encode(u.password()), EnumSet.copyOf(u.roles()));
                log.warn("created DEV user '{}' with roles {}", u.username(), u.roles());
            }
        };
    }
}
