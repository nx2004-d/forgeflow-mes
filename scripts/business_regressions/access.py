"""Access controls for synthetic users on the pre-validated Compose test project."""
from urllib.parse import quote

from .__main__ import Client
from .delivery import IMAGE, operator


def denied(action, *codes):
    try:
        action()
    except AssertionError as error:
        if "returned code 500:" in str(error) and any(
                message in str(error) for message in ("已停用", "没有启用的角色")):
            return
        if any(f"returned {kind} {code}:" in str(error) for code in codes for kind in ("HTTP", "code")):
            return
        raise
    raise AssertionError("Expected access to be denied")


def check_access(env):
    if not env.project.startswith("forgeflow-collab-test-"):
        raise ValueError("Run on a dedicated test project")
    anonymous = Client(env.api)
    before = env.sql("SELECT COUNT(*) FROM pro_feedback")
    for client in (anonymous, env.admin):
        for route, method in (("options", "GET"), ("order", "GET"), ("report", "POST")):
            denied(lambda: client.call("/badge/public/scan/" + route, method), 401, 403, 404)
    assert before == env.sql("SELECT COUNT(*) FROM pro_feedback")

    owner = operator(env, "owner", "mes:pro:workorder:list")
    other = operator(env, "peer", "mes:pro:workorder:list")
    avatar = owner.client.call("/system/user/profile/avatar", "POST",
                               form={"avatarfile": ("fixture.PNG", "image/png", IMAGE)})
    assert anonymous.request(quote(avatar["imgUrl"]))[1] == IMAGE
    assert anonymous.request("/badge/public/qrcode?target=synthetic")[1].startswith(b"\x89PNG")
    for plural in ("", "s"):
        uploaded = owner.client.call("/common/upload" + plural, "POST",
                                     form={"file" + plural: ("fixture.png", "image/png", IMAGE)})
        name = uploaded["fileName" + plural]
        for url in (quote(name), "/common/download/resource?resource=" + quote(name, safe="")):
            denied(lambda: anonymous.request(url), 401)
            denied(lambda: other.client.request(url), 403, 404)
            for client in (owner.client, env.admin):
                headers, content = client.request(url)
                assert content == IMAGE and "no-store" in headers["Cache-Control"]

    orders = "/mes/orders?pageNum=1&pageSize=1"
    for actor, entity in ((owner, "user"), (other, "role")):
        identifier = actor.id if entity == "user" else int(env.sql(
            f"SELECT role_id FROM sys_user_role WHERE user_id={actor.id}"))
        sessions = (actor.client, actor.relogin())
        for session in sessions:
            session.call(orders)
        for status in ("1", "0"):
            env.admin.call(f"/system/{entity}/changeStatus", "PUT",
                           {entity + "Id": identifier, "status": status})
            assert env.sql(f"SELECT status FROM sys_{entity} WHERE {entity}_id={identifier}") == status
            # One session stays idle throughout the suspension.
            for session in sessions[:1] if status == "1" else sessions:
                denied(lambda: session.call(orders), 401, 403)
            if status == "1":
                if entity == "user":
                    denied(actor.relogin, 401, 403)
                else:
                    denied(lambda: actor.relogin().call(orders), 401, 403)
                env.admin.call(orders)
        actor.relogin().call(orders)
    # A second role must survive the suspension of the first without retaining its permissions.
    extra = operator(env, "extra", "mes:sales:work")
    role = int(env.sql(f"SELECT role_id FROM sys_user_role WHERE user_id={extra.id}"))
    env.admin.call(f"/system/role/authUser/selectAll?roleId={role}&userIds={owner.id}", "PUT")
    combined = owner.relogin()
    assert set(combined.call("/getInfo")["permissions"]) == {"mes:sales:work", "mes:pro:workorder:list"}
    env.admin.call("/system/role/changeStatus", "PUT", {"roleId": role, "status": "1"})
    denied(lambda: combined.call(orders), 401, 403)
    current = owner.relogin()
    assert current.call("/getInfo")["permissions"] == ["mes:pro:workorder:list"]
    current.call(orders)
    return "legacy disabled, private files isolated, account/role revocation across sessions and mixed roles"
