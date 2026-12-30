ALTER TABLE operations
    ALTER COLUMN target_grn DROP NOT NULL,
    ADD COLUMN target_id VARCHAR(17);

ALTER TABLE operations
    ADD CONSTRAINT ck_operations_target CHECK (
        (target_grn IS NOT NULL AND target_id IS NULL)
        OR (target_grn IS NULL AND target_id IS NOT NULL)
    );

CREATE TABLE team_dissolution_children (
    id VARCHAR(40) PRIMARY KEY,
    parent_operation_id VARCHAR(15) NOT NULL REFERENCES operations(id) ON DELETE CASCADE,
    resource_type VARCHAR(16) NOT NULL,
    resource_id VARCHAR(17) NOT NULL,
    child_operation_id VARCHAR(15) REFERENCES operations(id),
    initiation_failed BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_team_dissolution_child UNIQUE (parent_operation_id, resource_type, resource_id)
);
