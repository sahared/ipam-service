CREATE TABLE allocation (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    pool_id             UUID NOT NULL REFERENCES pool (id),
    cidr                CIDR NOT NULL,
    owner               TEXT NOT NULL,
    reason              TEXT,
    ticket              TEXT,
    -- Reserved for later idempotency work; unused in Week 2.
    idempotency_key     TEXT,
    status              TEXT NOT NULL DEFAULT 'ACTIVE'
                        CHECK (status IN ('ACTIVE', 'RELEASED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX allocation_pool_id_idx ON allocation (pool_id);
CREATE INDEX allocation_owner_idx ON allocation (owner);

-- Hard non-overlap guard within a pool. inet_ops is required for && on cidr.
ALTER TABLE allocation
    ADD CONSTRAINT allocation_no_overlap
    EXCLUDE USING gist (
        pool_id WITH =,
        cidr inet_ops WITH &&
    )
    WHERE (status <> 'RELEASED');
