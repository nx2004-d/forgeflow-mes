-- Classify only employees whose existing grants match exactly one enabled template.
-- This writes classification metadata alone and skips all prior manual decisions.
INSERT INTO mes_staff_employee (user_id, department_code, template_id, mode, updated_by)
SELECT u.user_id, MIN(t.department_code), MIN(t.id), 'LEGACY', 'staff-auto-classify'
FROM sys_user u
CROSS JOIN mes_staff_template t
JOIN mes_staff_department d ON d.code = t.department_code
WHERE u.user_id <> 1 AND u.del_flag = '0'
  AND t.enabled = 1 AND d.enabled = 1
  AND NOT EXISTS (SELECT 1 FROM mes_staff_employee e WHERE e.user_id = u.user_id)
  AND JSON_TYPE(t.role_ids) = 'ARRAY' AND JSON_LENGTH(t.role_ids) > 0
  AND JSON_TYPE(t.workshop_ids) = 'ARRAY'
  -- Count every stored assignment, including obsolete or dangling references.
  AND JSON_LENGTH(t.role_ids) = (
      SELECT COUNT(*) FROM sys_user_role ur WHERE ur.user_id = u.user_id
  )
  AND JSON_LENGTH(t.workshop_ids) = (
      SELECT COUNT(*) FROM badge_user_department ud WHERE ud.user_id = u.user_id
  )
  -- The same counts must be explained by active, explicitly listed IDs.
  -- JSON_OVERLAPS checks top-level array elements instead of nested containment.
  AND JSON_LENGTH(t.role_ids) = (
      SELECT COUNT(*)
      FROM sys_user_role ur JOIN sys_role r ON r.role_id = ur.role_id
      WHERE ur.user_id = u.user_id AND r.status = '0' AND r.del_flag = '0'
        AND JSON_OVERLAPS(t.role_ids, JSON_ARRAY(r.role_id))
  )
  AND JSON_LENGTH(t.workshop_ids) = (
      SELECT COUNT(*)
      FROM badge_user_department ud JOIN md_workshop w ON w.workshop_id = ud.workshop_id
      WHERE ud.user_id = u.user_id AND w.enable_flag = 'Y'
        AND JSON_OVERLAPS(t.workshop_ids, JSON_ARRAY(w.workshop_id))
  )
GROUP BY u.user_id
HAVING COUNT(*) = 1;
