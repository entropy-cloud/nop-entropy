-- v1 ledger shape B whose version uniqueness is a raw unique index named
-- uk_version (rather than a unique constraint). Index names are schema-global
-- on H2; the v2 index names are table-qualified, so this v1 index stays on the
-- backup table untouched after the rename.
CREATE TABLE nop_db_migration_history (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    version VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    type VARCHAR(20) NOT NULL,
    checksum VARCHAR(64),
    installed_on TIMESTAMP NOT NULL,
    execution_time INTEGER NOT NULL,
    success BOOLEAN NOT NULL,
    installed_by VARCHAR(100),
    context VARCHAR(100),
    labels VARCHAR(500),
    error_message CLOB,
    create_time TIMESTAMP
);
CREATE UNIQUE INDEX uk_version ON nop_db_migration_history (version);

INSERT INTO nop_db_migration_history
    (id, version, description, type, checksum, installed_on, execution_time, success,
     installed_by, context, labels, error_message, create_time)
VALUES
    ('id-1', '1.0.0', 'init', 'VERSIONED', 'md5-b1', TIMESTAMP '2024-02-01 10:00:00', 7, TRUE,
     'alice', 'dev', 'a,b', 'boom', TIMESTAMP '2024-02-01 09:00:00'),
    ('id-2', '1.0.1', 'second', 'VERSIONED', 'md5-b2', TIMESTAMP '2024-02-02 10:00:00', 9, FALSE,
     'bob', NULL, NULL, NULL, NULL);
