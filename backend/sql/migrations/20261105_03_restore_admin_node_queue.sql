-- Restore the built-in administrator's department queue after node replacement.
-- Other users' department assignments are intentionally untouched.
DROP PROCEDURE IF EXISTS forgeflow_restore_admin_node_queue;
DELIMITER $$
CREATE PROCEDURE forgeflow_restore_admin_node_queue()
BEGIN
 DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
 START TRANSACTION;
 IF NOT EXISTS (SELECT 1 FROM sys_user WHERE user_id=1 AND status='0' AND del_flag='0')
    OR (SELECT COUNT(*) FROM md_workshop WHERE workshop_code LIKE 'FORGEFLOW-N%' AND enable_flag='Y')<>13
    OR NOT EXISTS (SELECT 1 FROM md_workshop WHERE workshop_code='FORGEFLOW-N001' AND enable_flag='Y')
 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Administrator or node configuration changed; review before applying'; END IF;
 INSERT INTO badge_user_department(user_id,workshop_id,primary_flag,create_by,create_time)
 SELECT 1,w.workshop_id,'N','node_queue_restore',NOW() FROM md_workshop w
 WHERE w.workshop_code LIKE 'FORGEFLOW-N%' AND w.enable_flag='Y'
   AND NOT EXISTS (SELECT 1 FROM badge_user_department d WHERE d.user_id=1 AND d.workshop_id=w.workshop_id);
 COMMIT;
END$$
DELIMITER ;
CALL forgeflow_restore_admin_node_queue();
DROP PROCEDURE forgeflow_restore_admin_node_queue;
