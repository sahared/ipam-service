-- Week 5: append-only audit trail for pool/allocation lifecycle events.

CREATE TABLE audit_event (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type          TEXT NOT NULL
                        CHECK (event_type IN (
                            'POOL_CREATED',
                            'ALLOCATION_CREATED',
                            'ALLOCATION_RELEASED'
                        )),
    pool_id             UUID REFERENCES pool (id),
    allocation_id       UUID REFERENCES allocation (id),
    actor               TEXT,
    reason              TEXT,
    ticket              TEXT,
    detail              TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX audit_event_pool_id_created_idx
    ON audit_event (pool_id, created_at DESC);

CREATE INDEX audit_event_allocation_id_created_idx
    ON audit_event (allocation_id, created_at DESC)
    WHERE allocation_id IS NOT NULL;

CREATE INDEX audit_event_type_created_idx
    ON audit_event (event_type, created_at DESC);

COMMENT ON TABLE audit_event IS
    'Append-only who/when/why trail for pool create, allocate, and release.';
