package com.recon.recon.audit;

import com.recon.recon.security.CurrentUser;

/** Who did it: a person (their user id + name, from the verified token) or the system (e.g. a recon run). */
public record Actor(Long userId, String label) {

    public static Actor user(CurrentUser user) {
        return new Actor(user.id(), user.username());
    }

    public static Actor run(long runId) {
        return new Actor(null, "system:run-" + runId);
    }
}
