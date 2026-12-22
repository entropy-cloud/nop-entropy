-- v1 ledger shape A with one unmappable row: the version column is nullable
-- here, so a row with a null version can exist. The shape is still detected as
-- V1_A (8 columns with success), the upgrade imports the mappable row and must
-- stop at IMPORTED, never DONE.
CREATE TABLE nop_db_migration_history (
    version VARCHAR(200),
    description VARCHAR(500),
    type VARCHAR(20),
    checksum VARCHAR(100),
    installed_on TIMESTAMP,
    execution_time BIGINT,
    success BOOLEAN,
    installed_by VARCHAR(100)
);

INSERT INTO nop_db_migration_history
    (version, description, type, checksum, installed_on, execution_time, success, installed_by)
VALUES
    ('1.0.0', 'ok', 'VERSIONED', 'md5-x', TIMESTAMP '2024-01-01 10:00:00', 1, TRUE, 'alice'),
    (NULL, 'bad', NULL, NULL, NULL, NULL, NULL, NULL);
