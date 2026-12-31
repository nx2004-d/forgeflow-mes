#!/bin/sh
# Local Compose only. Read the atomic snapshot once so all checks come from the same probe.
set -eu
[ -f "$FORGEFLOW_WATCH_STATUS_FILE" ] || exit 1
report=$(cat "$FORGEFLOW_WATCH_STATUS_FILE")
checked=$(printf '%s\n' "$report" | sed -n 's/.*"checkedAt"[[:space:]]*:[[:space:]]*\([1-9][0-9]\{9\}\)[0-9]\{3\}[[:space:]]*[,}].*/\1/p')
case "$checked" in ''|*[!0-9]*) exit 1 ;; esac
age=$(( $(date +%s) - checked ))
[ "$age" -ge -5 ] && [ "$age" -le 60 ] || exit 1
for key in database orders cache; do
    printf '%s\n' "$report" | grep -Eq "\"$key\"[[:space:]]*:[[:space:]]*true[[:space:]]*[,}]" || exit 1
done
# CaptchaController returns a flat AjaxResult, including on business errors.
# Keep the body in memory only and require both HTTP 200 and a single numeric code 200.
reply=$(curl --noproxy '*' --fail --silent --max-time 3 --write-out '#%{http_code}' http://127.0.0.1:8080/captchaImage) || exit 1
case "$reply" in *'"code"'*'"code"'*) exit 1 ;; esac
printf '%s' "$reply" | tr '\r\n' '  ' |
    LC_ALL=C grep -Eq '^[[:space:]]*\{([^{}]*,)?[[:space:]]*"code"[[:space:]]*:[[:space:]]*200[[:space:]]*(,[^{}]*)?\}[[:space:]]*#200$'
