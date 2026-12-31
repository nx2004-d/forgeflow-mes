-- Existing enrollments and batch references keep their identity, quantity, and iron assignment.
SET @stamping_material_change = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE()
          AND TABLE_NAME = 'mes_stamping_order'
          AND COLUMN_NAME = 'material_group'
    ),
    'DO 0',
    'ALTER TABLE mes_stamping_order
        ADD COLUMN material_group ENUM(''IRON'',''ALLOY'',''OTHER'')
            CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT ''IRON'',
        ADD INDEX idx_stamping_material_group (material_group, workorder_id)'
);
PREPARE stamping_material_change FROM @stamping_material_change;
EXECUTE stamping_material_change;
DEALLOCATE PREPARE stamping_material_change;

-- Account provisioning is separate. Each new role receives only the shared stamping workbench permission.
INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT roles.role_name,roles.role_key,roles.role_sort,'5','0','0','migration',NOW()
FROM (
    SELECT '合金品检员' AS role_name,'stamping_alloy_operator' AS role_key,102 AS role_sort
    UNION ALL SELECT '其他品检员','stamping_other_operator',103
) roles
WHERE NOT EXISTS (SELECT 1 FROM sys_role r WHERE r.role_key=roles.role_key AND r.del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:stamping:work'
WHERE r.role_key IN ('stamping_alloy_operator','stamping_other_operator') AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);
