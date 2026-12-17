-- V17: Issue #180 — personal access tokens (API tokens that act as one user).
--
-- Only the SHA-256 hash of a token is stored; the plaintext is shown once at
-- creation. A token carries no role of its own: the owning user's current
-- roles apply on every request, so disabling or demoting the user takes effect
-- immediately. Rows are soft-revoked (revoked_at) to keep an audit trail.
--
-- Per CLAUDE.md: no CONCURRENTLY (Flyway runs at startup before traffic).

CREATE TABLE IF NOT EXISTS api_token (
    id             BIGINT PRIMARY KEY,
    spring_user_id BIGINT NOT NULL REFERENCES spring_user(id) ON DELETE CASCADE,
    name           TEXT NOT NULL,
    token_hash     VARCHAR(64) NOT NULL UNIQUE,
    token_prefix   VARCHAR(16) NOT NULL,
    expires_at     TIMESTAMP WITH TIME ZONE,
    last_used_at   TIMESTAMP WITH TIME ZONE,
    revoked_at     TIMESTAMP WITH TIME ZONE,
    date_created   TIMESTAMP WITH TIME ZONE NOT NULL,
    last_updated   TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS api_token_spring_user_idx ON api_token (spring_user_id);
