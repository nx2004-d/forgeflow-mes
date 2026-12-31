SET NAMES utf8mb4;

UPDATE sys_role
SET role_name='电镀总管理员',update_by='migration',update_time=NOW()
WHERE role_key='plating_manager' AND role_name='电镀主管' AND del_flag='0';
