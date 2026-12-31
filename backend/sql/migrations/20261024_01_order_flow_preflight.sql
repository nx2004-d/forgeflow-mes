-- READ ONLY. Run and review before the migration, without --force.
SELECT VERSION() AS mysql_version;
SELECT workorder_code, COUNT(*) AS duplicate_count, GROUP_CONCAT(workorder_id ORDER BY workorder_id) AS ids
FROM pro_workorder GROUP BY workorder_code HAVING COUNT(*) > 1;
SELECT rule_code, COUNT(*) AS rule_count FROM sys_auto_code_rule
WHERE rule_code = 'WORKORDER_CODE' GROUP BY rule_code;
SELECT item_id, item_code, unit_of_measure, enable_flag FROM md_item WHERE item_id = 10022 OR item_code = 'CUSTOM-ORDER';
SELECT workshop_id, workshop_code, workshop_name, attr3, enable_flag FROM md_workshop
ORDER BY CASE WHEN attr3 IS NULL OR attr3 <= 0 THEN 9223372036854775807 ELSE attr3 END, workshop_id;
SELECT COUNT(*) AS orders FROM pro_workorder;
SELECT COUNT(*) AS feedback_records FROM pro_feedback;
SELECT COUNT(*) AS department_assignments FROM badge_user_department;
SELECT workorder_id, workstation_id, status, attr1, COUNT(*) AS duplicates FROM pro_feedback
GROUP BY workorder_id, workstation_id, status, attr1 HAVING COUNT(*) > 1;
SHOW INDEX FROM pro_feedback;
