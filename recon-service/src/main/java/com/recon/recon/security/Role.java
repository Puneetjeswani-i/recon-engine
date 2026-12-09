package com.recon.recon.security;

/** What a user may do. Spring Security sees them as authorities ROLE_OPS_MAKER etc. */
public enum Role {
    OPS_MAKER, OPS_CHECKER, ADMIN;

    public String authority() {
        return "ROLE_" + name();
    }
}
