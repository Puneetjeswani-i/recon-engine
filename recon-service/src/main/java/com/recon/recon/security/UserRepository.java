package com.recon.recon.security;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserAccount> findByUsername(String username) {
        return jdbc.sql("SELECT id, username, password_hash, roles, enabled FROM users WHERE username = :u")
                .param("u", username).query(UserRepository::map).optional();
    }

    public Optional<UserAccount> findById(long id) {
        return jdbc.sql("SELECT id, username, password_hash, roles, enabled FROM users WHERE id = :id")
                .param("id", id).query(UserRepository::map).optional();
    }

    public List<UserAccount> findAll() {
        return jdbc.sql("SELECT id, username, password_hash, roles, enabled FROM users ORDER BY id")
                .query(UserRepository::map).list();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM users").query(Long.class).single();
    }

    /** @param passwordHash already hashed: this class never sees a password */
    public UserAccount create(String username, String passwordHash, Set<Role> roles) {
        String[] roleNames = roles.stream().map(Role::name).sorted().toArray(String[]::new);
        long id = jdbc.sql("INSERT INTO users (username, password_hash, roles) VALUES (:u, :h, :r) RETURNING id")
                .param("u", username).param("h", passwordHash).param("r", roleNames)
                .query(Long.class).single();
        return new UserAccount(id, username, passwordHash, roles, true);
    }

    public void setEnabled(long id, boolean enabled) {
        jdbc.sql("UPDATE users SET enabled = :e WHERE id = :id").param("e", enabled).param("id", id).update();
    }

    private static UserAccount map(ResultSet rs, int n) throws SQLException {
        Array roles = rs.getArray(4);
        Set<Role> set = Arrays.stream((String[]) roles.getArray()).map(Role::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(Role.class)));
        return new UserAccount(rs.getLong(1), rs.getString(2), rs.getString(3), set, rs.getBoolean(5));
    }
}
