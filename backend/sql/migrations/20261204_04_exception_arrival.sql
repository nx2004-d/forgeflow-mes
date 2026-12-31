SET @arrival_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='mes_coat_route' AND column_name='arrival_only'),
    'SELECT 1', 'ALTER TABLE mes_coat_route ADD COLUMN arrival_only TINYINT NOT NULL DEFAULT 0');
PREPARE arrival_ddl FROM @arrival_ddl;
EXECUTE arrival_ddl;
DEALLOCATE PREPARE arrival_ddl;

SET @arrival_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='mes_coat_event' AND column_name='evidence_ref'),
    'SELECT 1', 'ALTER TABLE mes_coat_event ADD COLUMN evidence_ref VARCHAR(120) NULL');
PREPARE arrival_ddl FROM @arrival_ddl;
EXECUTE arrival_ddl;
DEALLOCATE PREPARE arrival_ddl;
