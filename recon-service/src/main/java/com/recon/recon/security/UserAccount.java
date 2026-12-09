package com.recon.recon.security;

import java.util.Set;

/** A row of {@code users}. The id is what tokens and audit records refer to: names can repeat, ids can't. */
public record UserAccount(long id, String username, String passwordHash, Set<Role> roles, boolean enabled) {
}
