"""Local drill only. Use an idle, dedicated synthetic project and a new private directory."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import subprocess
import time

from .__main__ import ROOT, TestEnvironment
from .delivery import IMAGE


def docker(*args, data=None):
    return subprocess.run(["docker", *args], input=data, stdout=subprocess.PIPE,
                          timeout=180, check=True).stdout


def drill(env, target):
    target.mkdir(mode=0o700, exist_ok=False)
    backend = env.compose("ps", "-q", "backend")
    if not re.fullmatch("[a-f0-9]{64}", backend):
        raise ValueError("Expected one isolated backend")
    order = env.legacy_fixture("RECOVERY-" + env.run_id, "Synthetic recovery")
    # A small synthetic production photo and design file exercise separate directories.
    for directory in ("artwork", "uploads"):
        docker("exec", "-i", backend, "sh", "-ec",
               'mkdir -p "$1"; set -C; cat > "$1/$2.png"', "sh",
               "/runtime/" + directory, env.run_id, data=IMAGE)
    db = target / "forgeflow_test.sql"
    files = target / "runtime.tar.gz"
    dump = docker("exec", env.mysql_id, "sh", "-ec",
                  'test "$MYSQL_DATABASE" = forgeflow_test; export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; '
                  'exec mysqldump -uroot --single-transaction --no-tablespaces --hex-blob '
                  '--set-gtid-purged=OFF --routines --events --triggers forgeflow_test')
    db.write_bytes(dump)
    files.write_bytes(docker("exec", backend, "tar", "-C", "/runtime", "-czf", "-", "."))
    # No host ports, shared volumes, network or persistent restore credentials.
    replica = docker("run", "-d", "--rm", "--network=none", "--tmpfs", "/recovered",
                     "--tmpfs", "/var/lib/mysql:size=1g",
                     "-e", "MYSQL_ALLOW_EMPTY_PASSWORD=yes", "-e", "MYSQL_DATABASE=forgeflow_test",
                     "mysql:8.0.44", "--skip-networking").decode().strip()
    try:
        for _ in range(150):
            if subprocess.run(["docker", "exec", replica, "sh", "-c",
                               'test "$(cat /proc/1/comm)" = mysqld && mysql -uroot forgeflow_test -e "SELECT 1"'],
                              capture_output=True, timeout=10).returncode == 0:
                break
            time.sleep(1)
        else:
            raise TimeoutError("Restore database did not start")
        # Use a socket-only login within the throwaway database.
        mysql = ("exec", "-i", replica, "mysql", "-uroot", "-N", "-B", "forgeflow_test")
        docker(*mysql, data=db.read_bytes())
        query = ("SELECT workorder_id,workorder_code,serial_no,quantity,status FROM pro_workorder "
                 "ORDER BY workorder_id; SELECT workorder_id,seq_no,stage_status FROM badge_order_stage "
                 "ORDER BY workorder_id,seq_no,stage_id; "
                 "SELECT workorder_id,lot_id,stage_id,quantity,state,owner_id,revision FROM mes_route_lot "
                 "ORDER BY workorder_id,lot_id; SELECT workorder_id,sha256 FROM pro_workorder_artwork "
                 "ORDER BY workorder_id,sha256;")
        original = env.sql(query)
        restored = docker(*mysql, data=query.encode()).decode().rstrip("\r\n")
        if not original or str(order) + "\t" not in original or restored != original:
            raise RuntimeError("Order or stage mismatch")
        docker("exec", "-i", replica, "tar", "-C", "/recovered", "-xzf", "-", data=files.read_bytes())
        def manifest(container, root):
            return docker("exec", container, "sh", "-ec",
                          'cd "$1"; find . -type f -exec sha256sum {} + | LC_ALL=C sort', "sh", root)
        hashes = manifest(backend, "/runtime")
        if hashes.count(sha256(IMAGE).hexdigest().encode()) < 2 or manifest(replica, "/recovered") != hashes:
            raise RuntimeError("File mismatch")
        report = {"orders": int(env.sql("SELECT COUNT(*) FROM pro_workorder")),
                  "stages": int(env.sql("SELECT COUNT(*) FROM badge_order_stage")),
                  "lots": int(env.sql("SELECT COUNT(*) FROM mes_route_lot")),
                  "artworks": int(env.sql("SELECT COUNT(*) FROM pro_workorder_artwork")),
                  "files": len(hashes.splitlines()), "matched": True,
                  "sha256": {p.name: sha256(p.read_bytes()).hexdigest() for p in (db, files)}}
        (target / "verified.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report))
    finally:
        docker("stop", "-t", "15", replica)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("suffix")
    parser.add_argument("offset", type=int)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    target = args.directory.resolve()
    if (not re.fullmatch("[a-z0-9]+(-[a-z0-9]+)*", args.suffix) or not 0 < args.offset <= 9000
            or target == ROOT or ROOT in target.parents or str(target).startswith("\\\\")):
        parser.error("Use a dedicated project, positive offset and new local directory outside the checkout")
    drill(TestEnvironment(args.suffix, args.offset), target)
