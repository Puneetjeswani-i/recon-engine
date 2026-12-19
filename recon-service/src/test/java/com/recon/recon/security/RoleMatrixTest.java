package com.recon.recon.security;

import static com.recon.recon.security.Role.ADMIN;
import static com.recon.recon.security.Role.OPS_CHECKER;
import static com.recon.recon.security.Role.OPS_MAKER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The access policy as one table: every endpoint, and who may call it. Each row is tried as every role and with no
 * token at all, so the table is checked in both directions: listed roles get in, everyone else is turned away.
 * A second test fails if a controller has an endpoint the table doesn't mention, so a new endpoint can't ship
 * without someone deciding who may call it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RoleMatrixTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    /** Who may call each endpoint. Paths are written exactly as the controllers map them. */
    static final List<Access> POLICY = List.of(
            open(POST, "/auth/login"),

            allow(POST, "/settlement-files", OPS_MAKER, ADMIN),
            allow(GET, "/settlement-files/{id}", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(GET, "/settlement-files/{id}/rejects", OPS_MAKER, OPS_CHECKER, ADMIN),

            allow(POST, "/recon-runs", OPS_MAKER, ADMIN),
            allow(GET, "/recon-runs/{id}/summary", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(GET, "/recon-runs/{id}/results", OPS_MAKER, OPS_CHECKER, ADMIN),

            allow(GET, "/breaks", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(GET, "/breaks/{id}", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(GET, "/breaks/{id}/suggestion", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(POST, "/breaks/{id}/assign", OPS_MAKER, OPS_CHECKER),
            allow(POST, "/breaks/{id}/comments", OPS_MAKER, OPS_CHECKER),

            allow(POST, "/breaks/{breakId}/adjustments", OPS_MAKER),
            allow(POST, "/adjustments/{id}/approve", OPS_CHECKER),
            allow(POST, "/adjustments/{id}/reject", OPS_CHECKER),
            allow(GET, "/adjustments", OPS_MAKER, OPS_CHECKER, ADMIN),
            allow(GET, "/adjustments/{id}", OPS_MAKER, OPS_CHECKER, ADMIN),

            allow(POST, "/users", ADMIN),
            allow(GET, "/users", ADMIN),
            allow(POST, "/users/{id}/disable", ADMIN));

    @Autowired
    MockMvcTester mvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @ParameterizedTest(name = "{0} as {1}")
    @MethodSource("everyEndpointAsEveryone")
    void onlyTheListedRolesGetIn(Access row, String who) {
        Optional<Role> role = who.equals("anonymous") ? Optional.empty() : Optional.of(Role.valueOf(who));

        MockHttpServletResponse response = mvc.perform(request(row, role)).getResponse();
        int status = response.getStatus();
        // Security's own 401 asks for a token (WWW-Authenticate: Bearer); a handler's 401 (login's "bad
        // credentials") doesn't, and means the request got in.
        boolean refused = status == 403 || (status == 401 && response.getHeader("WWW-Authenticate") != null);

        if (row.isOpen() || role.filter(row.allowed()::contains).isPresent()) {
            // Past security: whatever the handler says (404 for the made-up id, 400 for the empty body) is fine.
            assertThat(refused).as("%s as %s should get in, got %d", row, who, status).isFalse();
        } else if (role.isEmpty()) {
            assertThat(status).as("%s with no token", row).isEqualTo(401);
        } else {
            assertThat(status).as("%s as %s should be refused", row, who).isEqualTo(403);
        }
    }

    @Test
    void theTableAndTheControllersListTheSameEndpoints() {
        Set<String> mapped = mappings.getHandlerMethods().entrySet().stream()
                .filter(e -> e.getValue().getBeanType().getPackageName().startsWith("com.recon"))
                .flatMap(e -> e.getKey().getMethodsCondition().getMethods().stream()
                        .flatMap(m -> e.getKey().getPatternValues().stream().map(p -> m + " " + p)))
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> listed = POLICY.stream().map(Access::toString).collect(Collectors.toCollection(TreeSet::new));

        assertThat(listed).as("endpoints in POLICY: add the missing ones, remove ones that don't exist")
                .isEqualTo(mapped);
    }

    static Stream<Arguments> everyEndpointAsEveryone() {
        return POLICY.stream().flatMap(row -> Stream.concat(
                Arrays.stream(Role.values()).map(Role::name), Stream.of("anonymous"))
                .map(who -> Arguments.of(row, who)));
    }

    static RequestBuilder request(Access row, Optional<Role> role) {
        String uri = row.path().replaceAll("\\{[^}]+}", "999999");
        RequestPostProcessor token = role.<RequestPostProcessor>map(r -> Auth.as(42, r)).orElse(req -> req);
        return UPLOADS.contains(row.toString())
                ? MockMvcRequestBuilders.multipart(row.method(), uri).file("file", new byte[0]).with(token)
                : MockMvcRequestBuilders.request(row.method(), uri)
                        .contentType(MediaType.APPLICATION_JSON).content("{}").with(token);
    }

    /** Endpoints that take a file rather than JSON. */
    static final Set<String> UPLOADS = Set.of("POST /settlement-files");

    // --- the table's rows

    record Access(HttpMethod method, String path, Set<Role> allowed, boolean isOpen) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    static Access allow(HttpMethod method, String path, Role... roles) {
        Set<Role> allowed = roles.length == 0 ? EnumSet.noneOf(Role.class) : EnumSet.copyOf(Arrays.asList(roles));
        return new Access(method, path, allowed, false);
    }

    static Access open(HttpMethod method, String path) {
        return new Access(method, path, EnumSet.noneOf(Role.class), true);
    }
}
