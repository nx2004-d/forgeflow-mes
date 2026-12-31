SET @coat_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='mes_plating_handoff_line' AND column_name='coat_return_line_id'),'SELECT 1',
'ALTER TABLE mes_plating_handoff_line MODIFY inspection_id BIGINT NULL, ADD COLUMN coat_return_line_id BIGINT NULL, ADD INDEX idx_coat_handoff_lot(coat_return_line_id), ADD CONSTRAINT fk_coat_handoff_lot FOREIGN KEY(coat_return_line_id) REFERENCES mes_plating_return_line(return_line_id), ADD CONSTRAINT chk_coat_handoff_source CHECK(inspection_id IS NOT NULL OR coat_return_line_id IS NOT NULL)');
PREPARE coat_ddl FROM @coat_ddl;
EXECUTE coat_ddl;
DEALLOCATE PREPARE coat_ddl;
INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '上色试点质量复核',0,101,'F','0','0','mes:coating:review','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:coating:review');
