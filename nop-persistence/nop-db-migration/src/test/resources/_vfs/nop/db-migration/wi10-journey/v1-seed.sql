-- WI10 journey seed: a dedicated v1 ledger (hand-written shape A DDL) with exactly
-- one SUCCEEDED row (0.9.0) and the business table that row represents.
-- Deliberately NOT shape-a.sql: that fixture imports FAILED / DIRTY / repeatable rows,
-- and a DIRTY row would block the whole journey before its first migrate.
CREATE TABLE nop_db_migration_history (
    version VARCHAR(200) NOT NULL PRIMARY KEY,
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
    ('0.9.0', 'legacy baseline', 'VERSIONED', 'md5-legacy', TIMESTAMP '2024-01-01 10:00:00', 7, TRUE, 'legacy');

CREATE TABLE wi10_legacy_order (
    id INT NOT NULL PRIMARY KEY,
    note VARCHAR(50)
);

INSERT INTO wi10_legacy_order (id, note) VALUES (1, 'kept');
