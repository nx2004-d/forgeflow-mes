#!/usr/bin/env bash
# 只模拟迁移器的只读查询，不连接数据库。
set -euo pipefail
export LC_ALL=C
cd "$(dirname "$0")/../.."
export FORGEFLOW_DB_NAME=forgeflow_test FORGEFLOW_DB_PASSWORD=unused FORGEFLOW_MIGRATION_DRY_RUN=1
export FORGEFLOW_MIGRATION_DIR=backend/sql/migrations FORGEFLOW_MIGRATION_LEDGER_SQL=backend/sql/schema_migration.sql
unset FORGEFLOW_MIGRATION_RETRY

mysql() {
  case "${!#}" in
    '--execute=SELECT 1'|'--execute=SELECT COUNT(*)'*) echo 1 ;;
    '--execute=SELECT filename,checksum,status,applied_by FROM schema_migration ORDER BY BINARY filename') printf '%s\n' "$ledger" ;;
    *) echo "Unexpected SQL" >&2; return 1 ;;
  esac
}
export -f mysql
export ledger
files=("$FORGEFLOW_MIGRATION_DIR"/*.sql)
names=("${files[@]##*/}")
rows=()
for file in "${files[@]}"; do
  sum=$(sha256sum "$file")
  rows+=("${file##*/}"$'\t'"${sum%% *}"$'\tapplied\tdb-migrate-v2')
done
gap=20261217_03_order_reorder.sql
[[ "${files[76]##*/}" == "$gap" ]]

check() {
  local expected=$1 output
  local -a actual
  shift
  printf -v ledger '%s\n' "$@"
  if output=$(bash infra/db/migrate.sh 2>&1); then
    [[ "$expected" != reject && "$output" == *"DRY-RUN 将执行 $expected，"* ]] || { echo "$output"; exit 1; }
    if (( expected > 0 )); then
      mapfile -t actual < <(printf '%s\n' "$output" | sed -n 's/^\[migrate\] DRY-RUN 将执行 \(.*\.sql\)$/\1/p')
      [[ "${actual[*]}" == "${plan[*]}" ]] || { echo "Unexpected plan: $output"; exit 1; }
    fi
  elif [[ "$expected" != reject || "$output" != *'[migrate] ERROR'* ]]; then
    echo "$output"; exit 1
  fi
}

prefix=("${rows[@]:0:76}")
tail=("${rows[@]:77:3}")
pending=$(("${#rows[@]}" - 79))
plan=("$gap" "${names[@]:80}")
check "$pending" "${prefix[@]}" "${tail[@]}"
check 0 "${rows[@]}"
check reject "${prefix[@]}" "${rows[77]}" "${rows[79]}"
check reject "${prefix[@]}" "${rows[77]}" "${rows[77]}" "${rows[79]}"
check reject "${prefix[@]}" "${rows[77]}" "${rows[78]}" "${rows[79]/applied/failed}"
check reject "${prefix[@]}" "${rows[77]/$'\t'/$'\tx'}" "${rows[78]}" "${rows[79]}"
check reject "${prefix[@]}" "${rows[76]/applied/running}" "${tail[@]}"
check reject "${prefix[@]}" "${rows[76]/applied/failed}" "${tail[@]}"
export FORGEFLOW_MIGRATION_RETRY=$gap
check "$pending" "${prefix[@]}" "${rows[76]/applied/failed}" "${tail[@]}"
unset FORGEFLOW_MIGRATION_RETRY

# 两条已发布分支、补跑中途退出和后续正常追加。完整核对预计执行的顺序。
prefix=("${rows[@]:0:94}")
session=${rows[94]}
templates=${rows[95]}
history=${rows[96]}
legacy=${rows[97]}
upgrade() {
  local i
  local -a plan=()
  for i in $1; do plan+=("${names[i]}"); done
  plan+=("${names[@]:98}")
  shift
  check "${#plan[@]}" "${prefix[@]}" "$@"
}
upgrade '95 96 97' "$session"
upgrade '94 96 97' "$templates"
upgrade '94 96' "$templates" "$legacy"
upgrade '95 97' "$session" "$history"
upgrade '96' "$session" "$templates" "$legacy"
upgrade '97' "$session" "$templates" "$history"

check reject "${prefix[@]}" "$history"
check reject "${prefix[@]}" "$session" "$legacy"
check reject "${prefix[@]}" "$templates" "$history"
check reject "${prefix[@]:0:93}" "$templates" "$legacy"
check reject "${prefix[@]}" "${templates/applied/baseline}" "$legacy"
check reject "${prefix[@]}" "${templates/db-migrate-v2/unknown}" "$legacy"
check reject "${prefix[@]}" "$session" "${history/$'\t'/$'\tx'}"
check reject "${prefix[@]}" "${session/applied/failed}" "$templates" "$legacy"
export FORGEFLOW_MIGRATION_RETRY=${names[94]}
check reject "${prefix[@]}" "${session/applied/running}" "$templates" "$legacy"
check reject "${prefix[@]}" "$session" "${templates/applied/failed}" "$history"
bad=${session/applied/failed}
check reject "${prefix[@]}" "${bad/$'\t'/$'\tx'}" "$templates" "$legacy"
upgrade '94 96 97' "${session/applied/failed}" "$templates"
upgrade '94 96' "${session/applied/failed}" "$templates" "$legacy"
export FORGEFLOW_MIGRATION_RETRY=${names[95]}
upgrade '95 97' "$session" "${templates/applied/failed}" "$history"
export FORGEFLOW_MIGRATION_RETRY=${names[96]}
upgrade '96' "$session" "$templates" "${history/applied/failed}" "$legacy"
echo 'Migration ledger checks passed'
