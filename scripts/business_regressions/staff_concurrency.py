"""Five concurrent legacy and template-based writers on a dedicated synthetic test project."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
import re
from secrets import token_hex
from threading import Barrier


@dataclass(frozen=True)
class Position:
    department: str
    template: int
    version: int
    role: int
    workshop: int


def _position(env, department, name, role_key):
    # Accept exactly one enabled, personal-scope, assignment-only role and one active coloring workshop.
    rows = env.sql(f"""
        SELECT t.id,t.version,r.role_id,w.workshop_id
        FROM mes_staff_template t JOIN mes_staff_department d ON d.code=t.department_code AND d.enabled=1
        JOIN sys_role r ON JSON_CONTAINS(t.role_ids,CAST(r.role_id AS JSON))
        JOIN md_workshop w ON JSON_CONTAINS(t.workshop_ids,CAST(w.workshop_id AS JSON))
        JOIN sys_role_menu rm ON rm.role_id=r.role_id JOIN sys_menu m ON m.menu_id=rm.menu_id
        WHERE t.department_code='{department}' AND t.name='{name}' AND t.enabled=1
          AND JSON_LENGTH(t.role_ids)=1 AND JSON_LENGTH(t.workshop_ids)=1
          AND w.workshop_code='FORGEFLOW-N011' AND w.enable_flag='Y'
          AND r.role_id<>1 AND BINARY r.role_key='{role_key}' AND r.data_scope='5'
          AND r.status='0' AND r.del_flag='0' AND m.status='0' AND m.menu_type='F'
          AND BINARY m.perms='mes:coloring:assign'
          AND (SELECT COUNT(*) FROM sys_role WHERE role_key=r.role_key)=1
          AND (SELECT COUNT(*) FROM sys_role_menu WHERE role_id=r.role_id)=1
    """).splitlines()
    if len(rows) == 1:
        return Position(department, *map(int, rows[0].split("\t")))
    return None


def _fixture(env, tag):
    preset = ("COLORING", "上色派工员", "staff_v1_color_assign")
    position = _position(env, *preset)
    if position:
        return preset, position

    # Never repair or broaden an existing template. Create only this run's isolated position.
    menu = int(env.sql("SELECT menu_id FROM sys_menu WHERE BINARY perms='mes:coloring:assign' "
                       "AND status='0' AND menu_type='F'"))
    workshop = int(env.sql("SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N011' AND enable_flag='Y'"))
    key, department, name = f"sc_{tag}", f"SC_{tag.upper()}", f"合成岗位{tag}"
    role = env.admin.call("/mes/staff/roles", "POST", {
        "roleName": name, "roleKey": key, "roleSort": 130, "status": "0",
        "menuIds": [menu], "menuCheckStrictly": False,
    })["data"]["role"]["roleId"]
    env.admin.call("/mes/staff/departments", "POST", {
        "code": department, "name": f"合成部门{tag}", "enabled": True, "sort": 130, "workshopCodes": ["FORGEFLOW-N011"],
    })
    env.admin.call("/mes/staff/templates", "POST", {
        "departmentCode": department, "name": name, "enabled": True, "roleIds": [role], "workshopIds": [workshop],
    })
    spec = department, name, key
    position = _position(env, *spec)
    if not position:
        raise AssertionError("Synthetic position must grant only the scoped coloring assignment")
    return spec, position


def _create(env, position, login, staff, duplicate, gate):
    # No login is required. Leave every new synthetic account disabled, even on a failed run.
    body = {"userName": login, "nickName": login, "password": token_hex(10), "status": "1"}
    if staff:
        path = "/mes/staff/employees"
        body.update(mode="DEFAULT", departmentCode=position.department, templateId=position.template,
                    templateVersion=position.version)
        expected = "returned code 409: 登录账号已存在"
    else:
        path = "/system/user"
        body.update(roleIds=[position.role], productionDeptIds=[position.workshop])
        expected = f"returned code 500: 新增用户'{login}'失败，登录账号已存在"
    gate.wait(timeout=30)
    try:
        result = env.admin.call(path, "POST", body)
    except Exception as error:
        if duplicate and str(error) == f"POST {path} {expected}":
            return None
        # Do not include account names, request bodies or raw database errors in CI output.
        lock_error = re.search(r"deadlock|lock wait timeout|死锁|锁等待", str(error), re.I)
        reason = "database lock failure" if lock_error else "unexpected creation failure"
        raise AssertionError(f"{path} concurrent staff regression: {reason}") from None
    if staff:
        row = result["data"]
        assert row["userName"] == login and row["status"] == "1" and row["mode"] == "DEFAULT"
        assert row["departmentCode"] == position.department and row["templateId"] == position.template
        assert row["roleIds"] == [position.role] and row["workshopIds"] == [position.workshop]
        return login, int(row["userId"])
    return login, None


def check_staff_concurrency(env):
    if (not re.fullmatch(r"forgeflow-collab-test-[a-z0-9]+(?:-[a-z0-9]+)*", env.project)
            or not re.fullmatch(r"[0-9a-f]{10}", env.run_id)
            or not re.fullmatch(r"http://127\.0\.0\.1:\d{4,5}/prod-api", env.api)
            or env.sql("SELECT DATABASE()") != "forgeflow_test"):
        raise RuntimeError("Concurrent creation requires a dedicated local TestEnvironment suffix")
    tag = env.run_id + token_hex(3)
    spec, position = _fixture(env, tag)
    names = [f"sc{tag}{index:02d}" for index in range(21)]
    selection = ",".join(f"'{name}'" for name in names)
    assert env.sql(f"SELECT COUNT(*) FROM sys_user WHERE user_name IN ({selection}) OR nick_name IN ({selection})") == "0"
    created = {}
    with ThreadPoolExecutor(max_workers=5) as pool:
        for start in range(0, 25, 5):
            duplicate = start == 20
            gate = Barrier(5)
            futures = [pool.submit(_create, env, position, names[20 if duplicate else i],
                                   i % 2 == 0, duplicate, gate) for i in range(start, start + 5)]
            results = [future.result() for future in futures]
            assert results.count(None) == (4 if duplicate else 0), "Expected one winner for the shared login"
            created.update(result for result in results if result is not None)

    # Unaggregated joins expose extra assignments. Only the staff endpoint creates a classification.
    assert len(created) == 21 and _position(env, *spec) == position
    rows = env.sql(f"""
        SELECT u.user_name,u.user_id,ur.role_id,ud.workshop_id,e.department_code,e.template_id,e.mode,
               BINARY u.nick_name=u.user_name AND u.user_id<>1 AND u.status='1' AND u.del_flag='0'
               AND ud.primary_flag='Y'
        FROM sys_user u LEFT JOIN sys_user_role ur ON ur.user_id=u.user_id
        LEFT JOIN badge_user_department ud ON ud.user_id=u.user_id
        LEFT JOIN mes_staff_employee e ON e.user_id=u.user_id
        WHERE u.user_name IN ({selection}) OR u.nick_name IN ({selection})
    """).splitlines()
    assert len(rows) == 21, "Missing employee or duplicate authorization"
    for row in rows:
        login, user, role, workshop, department, template, mode, valid = row.split("\t")
        assert valid == "1", "Expected an intact, disabled synthetic identity"
        assert login in created, "Unexpected or duplicate employee"
        expected_id = created.pop(login)
        assert (int(role), int(workshop)) == (position.role, position.workshop)
        if expected_id is None:
            assert (department, template, mode) == ("NULL", "NULL", "NULL")
        else:
            assert int(user) == expected_id
            assert (department, template, mode) == (position.department, str(position.template), "DEFAULT")
    assert not created
    return "Five writers created 20 staff (10 per entry), one duplicate winner, four friendly refusals, 21 scoped grants"
