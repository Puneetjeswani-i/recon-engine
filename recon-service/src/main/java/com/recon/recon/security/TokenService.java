package com.recon.recon.security;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/**
 * Issues tokens: {@code sub} = the user's id (stable), {@code username} for display, {@code roles}, {@code exp}.
 * Roles are copied into the token, so a role removed from a user only takes effect when their token expires:
 * one reason tokens are short-lived.
 */
@Service
public class TokenService {

    static final String ISSUER = "recon-service";
    static final String ROLES_CLAIM = "roles";
    static final String USERNAME_CLAIM = "username";

    private final JwtEncoder encoder;
    private final SecurityProperties props;
    private final Clock clock;

    public TokenService(JwtEncoder encoder, SecurityProperties props) {
        this.encoder = encoder;
        this.props = props;
        this.clock = Clock.systemUTC();
    }

    public record Token(String accessToken, String tokenType, long expiresIn) {
    }

    public Token issue(UserAccount user) {
        Instant now = clock.instant();
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(Long.toString(user.id()))
                .claim(USERNAME_CLAIM, user.username())
                .claim(ROLES_CLAIM, user.roles().stream().map(Role::name).sorted().toList())
                .issuedAt(now)
                .expiresAt(now.plus(props.tokenTtl()))
                .build();
        String jwt = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new Token(jwt, "Bearer", props.tokenTtl().toSeconds());
    }

    /** For tests: a token for any id and roles, signed with the real key. */
    public String issueFor(long userId, String username, List<Role> roles) {
        return issue(new UserAccount(userId, username, "", java.util.Set.copyOf(roles), true)).accessToken();
    }
}
