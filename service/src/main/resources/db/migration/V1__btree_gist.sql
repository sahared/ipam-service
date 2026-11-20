-- Required so scalar equality (pool_id WITH =) can share a GiST exclusion
-- constraint with cidr overlap (&&). See Postgres btree_gist docs.
CREATE EXTENSION IF NOT EXISTS btree_gist;
