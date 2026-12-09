package com.recon.recon.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code POST /auth/login {"username":"alice","password":"…"}} → a bearer token.
 * Wrong password, unknown user and disabled user all get the SAME 401, so the answer doesn't tell an attacker
 * which usernames exist. An unknown user still pays for one BCrypt check, so timing doesn't tell either.
 */
@RestController
public class AuthController {

    /** A real BCrypt hash of a random string: compared against when the user doesn't exist. */
    private final String noSuchUserHash;

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final TokenService tokens;

    public AuthController(UserRepository users, PasswordEncoder passwords, TokenService tokens) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.noSuchUserHash = passwords.encode(java.util.UUID.randomUUID().toString());
    }

    public record Login(String username, String password) {
    }

    @PostMapping("/auth/login")
    TokenService.Token login(@RequestBody Login login) {
        if (login == null || login.username() == null || login.password() == null) {
            throw badCredentials();
        }
        var user = users.findByUsername(login.username());
        boolean passwordOk = passwords.matches(login.password(), user.map(UserAccount::passwordHash).orElse(noSuchUserHash));
        if (user.isEmpty() || !passwordOk || !user.get().enabled()) {
            throw badCredentials();
        }
        return tokens.issue(user.get());
    }

    private static ResponseStatusException badCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "bad credentials");
    }
}
