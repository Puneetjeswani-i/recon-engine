package com.recon.recon.security;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN only (see SecurityConfig): create, list, disable users. Password hashes never leave this service. */
@RestController
@RequestMapping("/users")
public class UserController {

    private final UserRepository users;
    private final PasswordEncoder passwords;

    public UserController(UserRepository users, PasswordEncoder passwords) {
        this.users = users;
        this.passwords = passwords;
    }

    public record NewUser(String username, String password, Set<Role> roles) {
    }

    public record UserView(long id, String username, Set<Role> roles, boolean enabled) {
        static UserView of(UserAccount u) {
            return new UserView(u.id(), u.username(), u.roles(), u.enabled());
        }
    }

    @PostMapping
    ResponseEntity<UserView> create(@RequestBody NewUser body) {
        if (body == null || body.username() == null || body.roles() == null || body.roles().isEmpty()) {
            throw new IllegalArgumentException("username and at least one role are required");
        }
        if (body.password() == null || body.password().length() < 12) {
            throw new IllegalArgumentException("password must be at least 12 characters");
        }
        var created = users.create(body.username(), passwords.encode(body.password()), EnumSet.copyOf(body.roles()));
        return ResponseEntity.status(HttpStatus.CREATED).body(UserView.of(created));
    }

    @GetMapping
    List<UserView> list() {
        return users.findAll().stream().map(UserView::of).toList();
    }

    @PostMapping("/{id}/disable")
    ResponseEntity<Void> disable(@PathVariable long id) {
        users.setEnabled(id, false);
        return ResponseEntity.noContent().build();
    }
}
