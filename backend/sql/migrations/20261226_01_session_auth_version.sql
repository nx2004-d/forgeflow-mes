-- Apply before deploying the server. Existing sessions without a version must sign in again.
SET @ddl := IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='sys_user' AND column_name='auth_version'),
    'SELECT 1',
    'ALTER TABLE sys_user ADD COLUMN auth_version BIGINT NOT NULL DEFAULT 0 AFTER user_id');
PREPARE session_ddl FROM @ddl;
EXECUTE session_ddl;
DEALLOCATE PREPARE session_ddl;
