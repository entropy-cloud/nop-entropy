-- v1 ledger shape B: the old 13-column ORM entity (id primary key, version
-- unique key, success, error_message/context/labels/create_time). The id must
-- be dropped by the upgrade; the v1-only columns are preserved.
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
    create_time TIMESTAMP,
    CONSTRAINT uk_version UNIQUE (version)
);

INSERT INTO nop_db_migration_history
    (id, version, description, type, checksum, installed_on, execution_time, success,
     installed_by, context, labels, error_message, create_time)
VALUES
    ('id-1', '1.0.0', 'init', 'VERSIONED', 'md5-b1', TIMESTAMP '2024-02-01 10:00:00', 7, TRUE,
     'alice', 'dev', 'a,b', 'boom', TIMESTAMP '2024-02-01 09:00:00'),
    ('id-2', '1.0.1', 'second', 'VERSIONED', 'md5-b2', TIMESTAMP '2024-02-02 10:00:00', 9, FALSE,
     'bob', NULL, NULL, NULL, NULL);
