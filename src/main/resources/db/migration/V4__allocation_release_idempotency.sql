-- Week 3: release cooldown + idempotency uniqueness.
-- COOLING rows still participate in allocation_no_overlap (status <> 'RELEASED').

ALTER TABLE allocation
    DROP CONSTRAINT IF EXISTS allocation_status_check;

ALTER TABLE allocation
    ADD CONSTRAINT allocation_status_check
    CHECK (status IN ('ACTIVE', 'COOLING', 'RELEASED'));

ALTER TABLE allocation
    ADD COLUMN released_at TIMESTAMPTZ,
    ADD COLUMN reusable_after TIMESTAMPTZ;

COMMENT ON COLUMN allocation.released_at IS 'When the allocation was released (COOLING or RELEASED).';
COMMENT ON COLUMN allocation.reusable_after IS
    'Space may be reused at/after this instant; NULL when still ACTIVE.';

-- Idempotent allocate: same pool + key always maps to one row.
CREATE UNIQUE INDEX allocation_pool_idempotency_key_uidx
    ON allocation (pool_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX allocation_pool_cooling_reusable_idx
    ON allocation (pool_id, reusable_after)
    WHERE status = 'COOLING';
