SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_dispatch (
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    artwork_id BIGINT NOT NULL,
    carrier VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    tracking_no VARCHAR(128) NOT NULL DEFAULT '',
    quantity_result VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity_difference INT NOT NULL,
    operation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    closed_by BIGINT NOT NULL,
    closed_at DATETIME NOT NULL COMMENT 'UTC',
    PRIMARY KEY (workorder_id),
    CONSTRAINT fk_shipping_dispatch_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_shipping_dispatch_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT fk_shipping_dispatch_artwork FOREIGN KEY (artwork_id) REFERENCES pro_workorder_artwork(artwork_id),
    CONSTRAINT ck_shipping_carrier CHECK (carrier IN ('FEDEX','UPS')),
    CONSTRAINT ck_shipping_quantity CHECK ((quantity_result='ENOUGH' AND quantity_difference=0)
        OR (quantity_result IN ('SHORT','OVER') AND quantity_difference>0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_shipping_reminder (
    reminder_id BIGINT NOT NULL AUTO_INCREMENT,
    workorder_id BIGINT NOT NULL,
    stage_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    reminder_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message VARCHAR(500) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL COMMENT 'UTC',
    PRIMARY KEY (reminder_id),
    UNIQUE KEY uk_shipping_reminder_stage_type (stage_id,attempt_no,reminder_type),
    KEY idx_shipping_reminder_order (workorder_id),
    CONSTRAINT fk_shipping_reminder_order FOREIGN KEY (workorder_id) REFERENCES pro_workorder(workorder_id),
    CONSTRAINT fk_shipping_reminder_stage FOREIGN KEY (stage_id) REFERENCES badge_order_stage(stage_id),
    CONSTRAINT ck_shipping_reminder_type CHECK (reminder_type IN ('QUANTITY','PAYMENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

START TRANSACTION;

INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag,attr3,remark,create_by,create_time)
SELECT 'FORGEFLOW-N021','出货','Y',210,'包装品检后的最终工序','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM md_workshop WHERE workshop_code='FORGEFLOW-N021');

UPDATE md_workshop
SET workshop_name='出货',enable_flag='Y',attr3=210,attr1=NULL,update_by='migration',update_time=NOW()
WHERE workshop_code='FORGEFLOW-N021'
  AND (enable_flag<>'Y' OR workshop_name<>'出货' OR attr3 IS NULL OR attr3<>210 OR attr1='RETIRED_FLOW');

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '出货办理',0,105,'F','0','0','mes:shipping:work','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:shipping:work');

INSERT INTO sys_menu(menu_name,parent_id,order_num,menu_type,visible,status,perms,create_by,create_time)
SELECT '出货提醒',0,106,'F','0','0','mes:shipping:manage','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE perms='mes:shipping:manage');

INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag,create_by,create_time)
SELECT '出货负责人','shipping_operator',105,'5','0','0','migration',NOW()
WHERE NOT EXISTS (SELECT 1 FROM sys_role WHERE role_key='shipping_operator' AND del_flag='0');

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r JOIN sys_menu m ON m.perms='mes:shipping:work'
WHERE r.role_key='shipping_operator' AND r.del_flag='0'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);

-- Extend unfinished routes whose terminal node is packaging QC.
-- WAIT_CLOSE orders enter shipping only when the current QC attempt has a passing batch.
INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
    workshop_name_snapshot,stage_status,attempt_no,handed_off_at,updated_at)
SELECT f.flow_id,f.workorder_id,qc.seq_no+1,d.workshop_id,d.workshop_code,d.workshop_name,
    IF(f.flow_status='WAIT_CLOSE','WAIT_RECEIVE','BLOCKED'),1,
    IF(f.flow_status='WAIT_CLOSE',NOW(),NULL),NOW()
FROM badge_order_flow f
JOIN pro_workorder w ON w.workorder_id=f.workorder_id
JOIN badge_order_stage qc ON qc.flow_id=f.flow_id AND qc.seq_no>0 AND qc.workshop_code_snapshot='FORGEFLOW-N020'
JOIN md_workshop d ON d.workshop_code='FORGEFLOW-N021' AND d.enable_flag='Y'
WHERE w.status NOT IN ('FINISHED','CANCELED') AND COALESCE(w.parent_id,0)=0
  AND NOT EXISTS (SELECT 1 FROM badge_order_stage later WHERE later.flow_id=f.flow_id AND later.seq_no>qc.seq_no)
  AND NOT EXISTS (SELECT 1 FROM badge_order_stage shipping WHERE shipping.flow_id=f.flow_id
      AND shipping.seq_no>0 AND shipping.workshop_code_snapshot='FORGEFLOW-N021')
  AND (f.flow_status IN ('ACTIVE','ON_HOLD') OR (f.flow_status='WAIT_CLOSE' AND qc.stage_status='DONE'
      AND EXISTS (SELECT 1 FROM mes_packaging_qc_batch b WHERE b.stage_id=qc.stage_id
          AND b.attempt_no=qc.attempt_no AND b.photo_pass=1 AND b.quantity_pass=1)));

INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,
    remark,operation_id,source,created_at)
SELECT f.flow_id,f.workorder_id,s.stage_id,'HANDOFF_READY',s.attempt_no,'BLOCKED','WAIT_RECEIVE',
    '包装品检完成，待出货',CONCAT('shipping-cutover:',s.stage_id),'SYSTEM',NOW()
FROM badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id
WHERE f.flow_status='WAIT_CLOSE' AND s.workshop_code_snapshot='FORGEFLOW-N021' AND s.stage_status='WAIT_RECEIVE'
  AND NOT EXISTS (SELECT 1 FROM badge_order_flow_event e WHERE e.workorder_id=f.workorder_id
      AND e.operation_id=CONCAT('shipping-cutover:',s.stage_id));

UPDATE badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id
JOIN badge_order_flow_event e ON e.stage_id=s.stage_id AND e.operation_id=CONCAT('shipping-cutover:',s.stage_id)
SET f.flow_status='ACTIVE',f.current_stage_id=s.stage_id,f.closed_at=NULL,f.version=f.version+1,f.updated_at=NOW()
WHERE f.flow_status='WAIT_CLOSE' AND s.workshop_code_snapshot='FORGEFLOW-N021' AND s.stage_status='WAIT_RECEIVE';

COMMIT;
