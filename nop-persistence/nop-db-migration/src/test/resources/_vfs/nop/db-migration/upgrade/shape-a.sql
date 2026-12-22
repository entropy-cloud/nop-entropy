-- v1 ledger shape A: the hand-written 8-column DDL (version primary key,
-- success boolean, no error_message). It mixes every import edge: success
-- true/false/null, a null checksum/type/installed_on/execution_time row, a
-- repeatable version, and a 200-character version.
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
    ('1.0.0', 'init', 'VERSIONED', 'md5-a', TIMESTAMP '2024-01-01 10:00:00', 12, TRUE, 'alice'),
    ('1.0.1', 'broken', 'VERSIONED', 'md5-b', TIMESTAMP '2024-01-02 10:00:00', 34, FALSE, 'bob'),
    ('1.0.2', NULL, NULL, NULL, NULL, NULL, NULL, NULL),
    ('R__seed', 'seed', NULL, 'md5-r', TIMESTAMP '2024-01-03 10:00:00', 0, TRUE, 'carol'),
    (RPAD('LONG', 200, 'X'), 'long version', NULL, NULL, TIMESTAMP '2024-01-04 10:00:00', NULL, TRUE, 'dave');
