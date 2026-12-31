"""Optional release checks. Local/CI probes without release bindings still run normally."""
import hashlib
import json
import os
import re
import subprocess


def fingerprint(files):
    data = json.dumps(files, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(data).hexdigest()


def binding(context):
    files = context["files"]
    return {
        "id": context["id"], "sha": context["sha"], "files": fingerprint(files),
        "jar": files["forgeflow-admin.jar"],
        "web": fingerprint({key: value for key, value in files.items() if key.startswith("web/")}),
    }


def running_artifacts(env):
    """Hash the JAR and all served assets in the already checked Compose test project."""
    expected = {k: os.environ.get("FORGEFLOW_PROOF_" + k.upper()) for k in ("id", "sha", "files", "jar", "web")}
    if not any(expected.values()):
        return None
    if not all(expected.values()):
        raise ValueError("Incomplete release binding")

    def check(service, *args):
        cid = env.compose("ps", "-q", service)
        if not re.fullmatch("[a-f0-9]{64}", cid):
            raise ValueError("Expected one running " + service)
        return subprocess.check_output(["docker", "exec", cid, *args], encoding="utf-8", timeout=120)

    jar = check("backend", "sha256sum", "/app/forgeflow-admin.jar").split()[0]
    root = "/usr/share/nginx/html/"
    listing = check("web", "find", root, "-type", "f", "-exec", "sha256sum", "{}", "+")
    files = {}
    for line in listing.splitlines():
        checksum, name = line.split(maxsplit=1)
        if not name.startswith(root):
            raise ValueError("Unexpected web root")
        files["web/" + name[len(root):]] = checksum
    if jar != expected["jar"] or fingerprint(files) != expected["web"]:
        raise ValueError("Running service differs from the release candidate")
    return expected
