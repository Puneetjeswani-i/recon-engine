package com.recon.recon.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real logins and real tokens (no test shortcuts): what a token must and mustn't let through. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AuthTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    UserRepository users;

    @Autowired
    PasswordEncoder passwords;

    @Autowired
    JwtEncoder encoder;

    static final String SOME_GET = "/recon-runs/999999/summary";   // 404 once you're in

    String newUser(String password, Role... roles) {
        String name = "u" + UUID.randomUUID().toString().substring(0, 8);
        users.create(name, passwords.encode(password), EnumSet.copyOf(List.of(roles)));
        return name;
    }

    MvcTestResult login(String username, String password) {
        return mvc.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}").exchange();
    }

    String tokenFor(String username, String password) throws Exception {
        MvcTestResult r = login(username, password);
        assertThat(r).hasStatusOk();
        return com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.accessToken");
    }

    MvcTestResult get(String uri, String token) {
        return mvc.get().uri(uri).header("Authorization", "Bearer " + token).exchange();
    }

    @Test
    void loginGivesATokenThatOpensTheApi() throws Exception {
        String alice = newUser("correct-horse-battery", Role.OPS_MAKER);

        MvcTestResult r = login(alice, "correct-horse-battery");

        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.tokenType").isEqualTo("Bearer");
        assertThat(r).bodyJson().extractingPath("$.expiresIn").isEqualTo(3600);
        assertThat(get(SOME_GET, tokenFor(alice, "correct-horse-battery"))).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void noTokenIs401() {
        assertThat(mvc.get().uri(SOME_GET).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void wrongPasswordUnknownUserAndDisabledUserLookTheSame() throws Exception {
        String bob = newUser("bobs-real-password", Role.OPS_CHECKER);
        String carol = newUser("carols-password", Role.OPS_MAKER);
        users.setEnabled(users.findByUsername(carol).orElseThrow().id(), false);

        MvcTestResult wrongPassword = login(bob, "guess");
        MvcTestResult unknown = login("nobody-here", "guess");
        MvcTestResult disabled = login(carol, "carols-password");

        assertThat(wrongPassword).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(unknown).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(disabled).hasStatus(HttpStatus.UNAUTHORIZED);
        String body = wrongPassword.getResponse().getContentAsString();
        assertThat(unknown.getResponse().getContentAsString()).isEqualTo(body);
        assertThat(disabled.getResponse().getContentAsString()).isEqualTo(body);
    }

    @Test
    void theDatabaseNeverSeesThePassword() {
        String dave = newUser("daves-secret-password", Role.OPS_MAKER);
        String hash = users.findByUsername(dave).orElseThrow().passwordHash();
        assertThat(hash).doesNotContain("daves-secret-password").startsWith("$2");    // BCrypt
    }

    @Test
    void aTamperedTokenIsRejected() throws Exception {
        String erin = newUser("erins-password-1", Role.OPS_CHECKER);
        String token = tokenFor(erin, "erins-password-1");
        String[] parts = token.split("\\.");
        // swap the payload for one claiming ADMIN; keep the original signature
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"OPS_CHECKER\"", "\"ADMIN\"");
        String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];

        assertThat(get("/users", forged)).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRejected() {
        var otherKey = new javax.crypto.spec.SecretKeySpec("someone-elses-secret-someone-elses-0123".getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var theirs = new NimbusJwtEncoder(new com.nimbusds.jose.jwk.source.ImmutableSecret<>(otherKey));

        assertThat(get(SOME_GET, sign(theirs, Instant.now().plusSeconds(600)))).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void anUnsignedTokenIsRejected() {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"1\",\"roles\":[\"ADMIN\"],\"exp\":" + (Instant.now().getEpochSecond() + 600) + "}").getBytes(StandardCharsets.UTF_8));

        assertThat(get("/users", header + "." + payload + ".")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void anExpiredTokenIsRejected() {
        assertThat(get(SOME_GET, sign(encoder, Instant.now().minusSeconds(120)))).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void aValidTokenWithTheWrongRoleIs403() throws Exception {
        String frank = newUser("franks-password-1", Role.OPS_CHECKER);

        MvcTestResult r = mvc.post().uri("/recon-runs").header("Authorization", "Bearer " + tokenFor(frank, "franks-password-1"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"from\":\"2026-12-08\",\"to\":\"2026-12-08\"}").exchange();

        assertThat(r).hasStatus(HttpStatus.FORBIDDEN);       // who you are: fine (not 401). What you asked: not allowed.
    }

    @Test
    void anAdminCreatesUsersAndTheyCanLogIn() throws Exception {
        String admin = newUser("admins-password-1", Role.ADMIN);
        String token = tokenFor(admin, "admins-password-1");
        String name = "g" + UUID.randomUUID().toString().substring(0, 8);

        MvcTestResult created = mvc.post().uri("/users").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + name + "\",\"password\":\"a-long-enough-pw\",\"roles\":[\"OPS_MAKER\"]}").exchange();

        assertThat(created).hasStatus(HttpStatus.CREATED);
        assertThat(created.getResponse().getContentAsString()).doesNotContain("password");
        assertThat(login(name, "a-long-enough-pw")).hasStatusOk();
    }

    @Test
    void aShortPasswordIsRefused() throws Exception {
        String admin = newUser("admins-password-2", Role.ADMIN);

        MvcTestResult r = mvc.post().uri("/users").header("Authorization", "Bearer " + tokenFor(admin, "admins-password-2"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"shorty\",\"password\":\"short\",\"roles\":[\"OPS_MAKER\"]}").exchange();

        assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void healthIsOpenEverythingElseIsNot() {
        assertThat(mvc.get().uri("/actuator/health").exchange()).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/metrics").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri("/nothing-here").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    static String sign(JwtEncoder with, Instant expiresAt) {
        var claims = JwtClaimsSet.builder().issuer("recon-service").subject("1").claim("username", "x")
                .claim("roles", List.of("ADMIN")).issuedAt(expiresAt.minusSeconds(3600)).expiresAt(expiresAt).build();
        return with.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
