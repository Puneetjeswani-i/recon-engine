-- M8: who may use recon. Passwords are BCrypt hashes (never the password). Roles:
--   OPS_MAKER   works breaks, proposes adjustments, uploads files, starts runs
--   OPS_CHECKER works breaks, approves or rejects OTHER people's adjustments
--   ADMIN       manages users; deliberately can't move money (segregation of duties)
CREATE TABLE users (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username       TEXT        NOT NULL UNIQUE CHECK (username ~ '^[a-z][a-z0-9._-]{1,31}$'),
    password_hash  TEXT        NOT NULL,
    roles          TEXT[]      NOT NULL CHECK (roles <@ ARRAY['OPS_MAKER', 'OPS_CHECKER', 'ADMIN'] AND cardinality(roles) > 0),
    enabled        BOOLEAN     NOT NULL DEFAULT true,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
