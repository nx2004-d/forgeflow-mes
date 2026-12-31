"""Check staged Git blobs without printing file contents or credential values."""

from pathlib import Path
import re
import subprocess
import sys


MAX_FILE_SIZE = 25 * 1024 * 1024
ROOT = Path(__file__).resolve().parent.parent
REPORTS = "backend/forgeflow-mes/src/main/resources/reports"
REQUIRED_FILES = {
    f"{REPORTS}/fonts/NotoSansSC-Regular.ttf",
    f"{REPORTS}/fonts/OFL-NotoSansSC.txt",
    f"{REPORTS}/fonts/fonts.xml",
    f"{REPORTS}/jrxml/IQC.jrxml",
}
SECRET_FORMATS = {
    "Windows user directory": rb"(?i)\b[a-z]:[\\/]+Users[\\/]+(?!Public\b|Default\b)",
    "private network address": rb"\b(?:192\.168|10\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}\b(?!\.\d)",
    "credential in URL": rb"(?i)https?://[^/\s:@]{1,80}:[^/\s@]{1,150}@",
    "cloud secret": rb"\bsk-[a-zA-Z0-9]{32,}\b",
    "private key": rb"-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----",
    "GitHub credential": rb"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,})\b",
    "known API credential": rb"\b(?:AKIA[A-Z0-9]{16}|xox[baprs]-[A-Za-z0-9-]{16,}|sk-(?:proj-|svcacct-)[A-Za-z0-9_-]{28,})\b",
}
PRIVATE_ASSETS = {".xlsx", ".xls", ".xlsm", ".csv", ".dump", ".db", ".sqlite", ".zip", ".7z", ".jar", ".pfx", ".pem", ".p12", ".rar", ".bak", ".tar", ".log", ".docx", ".heic", ".mov"}
TEXT_ASSETS = {".properties", ".yaml", ".yml", ".env", ".json", ".js", ".sql", ".java", ".xml"}


def git(*args, input_data=None, acceptable=(0,)):
    result = subprocess.run(
        ["git", *args], cwd=ROOT, input=input_data, capture_output=True, check=False
    )
    if result.returncode not in acceptable:
        raise RuntimeError(result.stderr.decode("utf-8", errors="replace").strip())
    return result.stdout


def main():
    records = git("ls-files", "--stage", "-z").split(b"\0")
    files = {}
    findings = []
    for record in filter(None, records):
        header, raw_path = record.split(b"\t", 1)
        mode, object_id, stage = header.decode().split()
        path = raw_path.decode("utf-8")
        if stage != "0" or mode not in {"100644", "100755"}:
            findings.append(f"{path}: unexpected Git mode or unresolved index entry")
        else:
            files[path] = object_id
    for path in sorted(REQUIRED_FILES.difference(files)):
        findings.append(f"{path}: required report source or license missing")

    raw_paths = b"".join(path.encode() + b"\0" for path in files)
    ignored = git("check-ignore", "--no-index", "-z", "--stdin", input_data=raw_paths, acceptable=(0, 1))
    for raw_path in filter(None, ignored.split(b"\0")):
        findings.append(f"{raw_path.decode()}: ignored file in Git")

    for path in files:
        if path.startswith(("backups/", "uploads/", "logs/", "data/")) or Path(path).name in {".env.dev", ".env.test", "project.private.config.json"}:
            findings.append(f"{path}: private runtime file")
    total_bytes = 0
    with subprocess.Popen(
        ["git", "cat-file", "--batch"], cwd=ROOT, stdin=subprocess.PIPE, stdout=subprocess.PIPE
    ) as blobs:
        for path, object_id in files.items():
            blobs.stdin.write(object_id.encode() + b"\n")
            blobs.stdin.flush()
            header = blobs.stdout.readline().split()
            if len(header) != 3 or header[1] != b"blob":
                findings.append(f"{path}: Git blob unreadable")
                continue
            size = int(header[2])
            total_bytes += size
            content = blobs.stdout.read(size)
            blobs.stdout.read(1)
            if size > MAX_FILE_SIZE:
                findings.append(f"{path}: Git blob exceeds 25 MiB")
            suffix = Path(path).suffix.lower()
            if suffix in PRIVATE_ASSETS:
                findings.append(f"{path}: data, archive or generated binary")
            if content.startswith(b"version https://git-lfs.github.com/spec/v1\n"):
                findings.append(f"{path}: Git LFS content cannot be verified by this check")
            checked = content
            if path == "backend/forgeflow-mes/src/test/java/com/forgeflow/mes/badge/BadgeOrderFlowTest.java":
                # Only the synthetic fixtures in the URL validator test are exempt.
                addresses = {(10,253,78,21), (10,253,78,22), (10,0,0,256), (10,1,2,3),
                             (10,2,3,4), (10,0,0,1), (172,16,0,1), (172,31,255,255)}
                for octets in addresses:
                    value = ".".join(map(str, octets)).encode("ascii")
                    checked = re.sub(rb"(?<![0-9.])" + re.escape(value) + rb"(?![0-9.])", b"fixture", checked)
                checked = checked.replace(b"https://" + b"user:pass@example.test", b"invalid-example")
            for description, pattern in SECRET_FORMATS.items():
                if re.search(pattern, checked):
                    findings.append(f"{path}: possible {description}")
            if path.startswith("miniapp/") and suffix in TEXT_ASSETS:
                if re.search(rb"""["']wx[0-9a-f]{16}["']""", content, re.I):
                    findings.append(f"{path}: embedded WeChat app ID")
        blobs.stdin.close()

    for finding in findings:
        print(finding, file=sys.stderr)
    print(f"Checked {len(files)} staged files, {total_bytes / 1024**2:.1f} MiB, {len(findings)} findings.")
    return int(bool(findings) or not files)


if __name__ == "__main__":
    sys.exit(main())
