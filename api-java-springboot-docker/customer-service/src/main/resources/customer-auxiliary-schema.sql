-- Apply separately before starting any instance; the existing customers table is untouched.
CREATE TABLE IF NOT EXISTS customer_operations (
    id uuid PRIMARY KEY,
    subject text NOT NULL,
    operation_type text NOT NULL CHECK (operation_type IN ('CREATE', 'UPDATE')),
    target_id bigint,
    payload text,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    result_id bigint,
    result_code text,
    audit_status text NOT NULL DEFAULT 'PENDING' CHECK (audit_status IN ('PENDING', 'CONFIRMED', 'NOT_REQUIRED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    completed_at timestamptz,
    last_published_at timestamptz
);
CREATE INDEX IF NOT EXISTS customer_operations_pending_idx ON customer_operations (created_at)
    WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS customer_operations_audit_idx ON customer_operations (completed_at)
    WHERE status = 'SUCCEEDED' AND audit_status = 'PENDING';
CREATE INDEX IF NOT EXISTS customer_operations_failed_audit_idx ON customer_operations (completed_at)
    WHERE status = 'FAILED' AND audit_status = 'PENDING';
CREATE TABLE IF NOT EXISTS customer_cache_generation (
    id integer PRIMARY KEY CHECK (id = 1),
    generation bigint NOT NULL
);
INSERT INTO customer_cache_generation (id, generation) VALUES (1, 0) ON CONFLICT (id) DO NOTHING;
