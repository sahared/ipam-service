CREATE TABLE pool (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    parent_id           UUID REFERENCES pool (id),
    cidr                CIDR NOT NULL,
    name                TEXT NOT NULL,
    version             BIGINT NOT NULL DEFAULT 0,
    cooldown_seconds    INTEGER NOT NULL DEFAULT 0
                        CHECK (cooldown_seconds >= 0),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX pool_parent_id_idx ON pool (parent_id);

-- Sibling pools under the same parent must not overlap.
-- Roots (parent_id IS NULL) are enforced in the application layer because
-- NULL equality is not true in SQL exclusion constraints.
ALTER TABLE pool
    ADD CONSTRAINT pool_sibling_no_overlap
    EXCLUDE USING gist (
        parent_id WITH =,
        cidr inet_ops WITH &&
    )
    WHERE (parent_id IS NOT NULL);
