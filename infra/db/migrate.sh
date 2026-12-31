#!/usr/bin/env bash
# 仅用于本地协作库。用法与出错后的核对步骤见 README.md。
set -euo pipefail
export LC_ALL=C

log() { printf '[migrate] %s\n' "$*"; }
fail() { log "ERROR $*" >&2; exit 1; }

: "${FORGEFLOW_DB_NAME:?set FORGEFLOW_DB_NAME}"
: "${FORGEFLOW_DB_PASSWORD:?set FORGEFLOW_DB_PASSWORD}"
DB_USER="${FORGEFLOW_DB_USER:-forgeflow_local}"
DB_HOST="${FORGEFLOW_DB_HOST:-mysql}"
DB_PORT="${FORGEFLOW_DB_PORT:-3306}"
MIGRATION_DIR="${FORGEFLOW_MIGRATION_DIR:-/migrations}"
LEDGER_SQL="${FORGEFLOW_MIGRATION_LEDGER_SQL:-/schema_migration.sql}"
BASELINE="${FORGEFLOW_MIGRATION_BASELINE:-}"
DRY_RUN="${FORGEFLOW_MIGRATION_DRY_RUN:-0}"
RETRY="${FORGEFLOW_MIGRATION_RETRY:-}"

[[ "$FORGEFLOW_DB_NAME" == forgeflow_dev || "$FORGEFLOW_DB_NAME" == forgeflow_test ]] || fail '仅支持 forgeflow_dev 或 forgeflow_test'
[[ "$DB_USER" == forgeflow_local && "$DB_PORT" == 3306 ]] || fail '仅支持 forgeflow_local 和端口 3306'
[[ "$DB_HOST" == mysql || "$DB_HOST" == 127.0.0.1 || "$DB_HOST" == localhost ]] || fail '仅支持本地协作 MySQL'
[[ "$DRY_RUN" == 0 || "$DRY_RUN" == 1 ]] || fail 'FORGEFLOW_MIGRATION_DRY_RUN 只能是 0 或 1'
[[ -f "$LEDGER_SQL" ]] || fail "找不到台账定义 $LEDGER_SQL"

export MYSQL_PWD="$FORGEFLOW_DB_PASSWORD"
mysql_run() {
  mysql --no-defaults --protocol=TCP --host="$DB_HOST" --port="$DB_PORT" --user="$DB_USER" \
    --database="$FORGEFLOW_DB_NAME" --default-character-set=utf8mb4 --local-infile=0 \
    --skip-reconnect --binary-mode --batch --skip-column-names "$@"
}
query() { mysql_run --execute="$1"; }

for ((attempt=1; attempt<=60; attempt++)); do
  if query 'SELECT 1' >/dev/null 2>&1; then break; fi
  (( attempt < 60 )) || fail "数据库 $DB_HOST:$DB_PORT/$FORGEFLOW_DB_NAME 未就绪"
  sleep 2
done

# 在建台账前验证 db-init。不能让台账成为空库的第一张表，阻止后续初始化。
ready=$(query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='sys_config'")
[[ "$ready" == 1 ]] || fail '请先完成 db-init 初始化'
ready=$(query "SELECT COUNT(*) FROM sys_config WHERE config_key='forgeflow.collaboration.bootstrap.ready' AND config_value='1'")
[[ "$ready" == 1 ]] || fail '缺少协作库初始化完成标记，请先检查 db-init'

# 一次性读取台账，任何查询失败都须停止。未登记的文件只能追加在已核对的前缀之后。
rows=()
has_ledger=$(query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='schema_migration'")
if [[ "$has_ledger" == 1 ]]; then
  ledger=$(query "SELECT filename,checksum,status,applied_by FROM schema_migration ORDER BY BINARY filename")
  if [[ -n "$ledger" ]]; then mapfile -t rows <<< "$ledger"; fi
fi

shopt -s nullglob
files=("$MIGRATION_DIR"/*.sql)
(( ${#files[@]} > 0 )) || fail "未找到迁移脚本 $MIGRATION_DIR"
(( ${#rows[@]} <= ${#files[@]} )) || fail '台账中的迁移文件缺失，请核对当前版本'
sums=()
for i in "${!files[@]}"; do
  file="${files[i]}"
  name="${file##*/}"
  [[ -f "$file" && ! -L "$file" && "$name" =~ ^[0-9]{8}_[a-z0-9_]+\.sql$ && ${#name} -le 200 ]] || fail "无效迁移文件 $name"
  digest=$(sha256sum "$file")
  sums+=("${digest%% *}")
done

# 在 migrations 目录用 export LC_ALL=C 后执行 sha256sum *.sql | head -n 数量 | sha256sum 复核。
verify_manifest() {
  local count=$1 expected=$2 i manifest
  manifest=$(for ((i=0; i<count; i++)); do printf '%s  %s\n' "${sums[i]}" "${files[i]##*/}"; done | sha256sum)
  [[ "${manifest%% *}" == "$expected" ]] || fail "前 $count 条迁移文件清单或摘要不符"
}

# 旧版曾执行 18_01 至 18_03。仅在这批文件完全匹配时，把漏掉的续订脚本排到它们之后。
reorder=20261217_03_order_reorder.sql
if [[ ${#rows[@]} == 79 && "${rows[76]}" == 20261218_01_box_trace.sql$'\t'* ]] ||
   [[ ${#rows[@]} == 80 && "${rows[76]}" == "$reorder"$'\t'"${sums[76]}"$'\tfailed\tdb-migrate-v2' ]]; then
  (( ${#files[@]} >= 80 )) || fail "续订补跑缺少 $reorder 或历史脚本"
  verify_manifest 80 a488f6d98c025a9d5d42b5dcdd475f870d22233e6f92fa77a7fa52f73d316fc3
  if (( ${#rows[@]} == 80 )); then
    rows=("${rows[@]:0:76}" "${rows[@]:77:3}" "${rows[76]}")
  fi
  for i in 76 77 78; do
    [[ "${rows[i]}" == *$'\tapplied\tdb-migrate-v2' ]] || fail '续订补跑要求 18_01 至 18_03 均已成功执行'
  done
  files=("${files[@]:0:76}" "${files[@]:77:3}" "${files[76]}" "${files[@]:80}")
  sums=("${sums[@]:0:76}" "${sums[@]:77:3}" "${sums[76]}" "${sums[@]:80}")
fi

# 两支在共同的 94 条之后分别发布了模板、归类和会话、印刷迁移。
# 只调整本轮内存里的顺序。补跑失败时，按文件名排序的失败行可能在已成功行之前。
if (( ${#rows[@]} >= 95 && ${#rows[@]} <= 98 && ${#files[@]} >= 98 )); then
  branch=''
  completed=()
  unfinished=()
  for row in "${rows[@]:94}"; do
    IFS=$'\t' read -r name checksum status writer <<< "$row"
    if [[ "$status" == failed || "$status" == running ]]; then
      unfinished+=("$row")
      continue
    fi
    completed+=("$row")
    case "$name" in
      20261226_01_session_auth_version.sql) branch+=S ;;
      20261226_01_staff_templates.sql) branch+=T ;;
      20261226_05_history_print_intent.sql) branch+=H ;;
      20261228_01_staff_classify_legacy.sql) branch+=L ;;
      *) branch+=X ;;
    esac
  done
  order=()
  case "$branch" in
    T)   order=(95 94 96 97) ;;
    TL)  order=(95 97 94 96) ;;
    SH)  order=(94 96 95 97) ;;
    STL) order=(94 95 97 96) ;;
  esac
  if (( ${#order[@]} )); then
    verify_manifest 98 693d75c7c9b39f6a215b0aae35b9e75cd59337dafc4912f60e9593d760176591
    for row in "${completed[@]}"; do
      [[ "$row" == *$'\tapplied\tdb-migrate-v2' ]] || fail '分支补跑要求已登记的分支增量均已成功执行'
    done
    rows=("${rows[@]:0:94}" "${completed[@]}" "${unfinished[@]}")
    original_files=("${files[@]}")
    original_sums=("${sums[@]}")
    for i in "${!order[@]}"; do
      files[94+i]="${original_files[order[i]]}"
      sums[94+i]="${original_sums[order[i]]}"
    done
    if (( ${#unfinished[@]} )); then
      next=$((94 + ${#completed[@]}))
      [[ "${unfinished[0]}" == "${files[next]##*/}"$'\t'"${sums[next]}"$'\t'* ]] || fail '补跑记录与下一条迁移文件或摘要不符'
    fi
  fi
fi

failed=''
for i in "${!files[@]}"; do
  name="${files[i]##*/}"
  if (( i < ${#rows[@]} )); then
    IFS=$'\t' read -r previous checksum status writer <<< "${rows[i]}"
    [[ "$writer" == db-migrate-v2 ]] || fail '旧台账未核实基线，保留原表并按文档核对起点'
    [[ "$previous" == "$name" ]] || fail "台账顺序不符或存在缺口，请核对 $name"
    case "$status" in
      baseline|applied)
        [[ "$checksum" == "${sums[i]}" ]] || fail "$name 与已登记的内容不同，请恢复原文件并追加新迁移"
        ;;
      failed)
        (( i + 1 == ${#rows[@]} )) || fail '失败记录后还有其他迁移，请核对台账'
        failed="$name"
        ;;
      running) fail "$name 正在执行或曾中断，请先核对进程和实际变更" ;;
      *) fail "$name 的台账状态无效" ;;
    esac
  fi
done

start=${#rows[@]}
if [[ -n "$failed" ]]; then
  [[ "$RETRY" == "$failed" ]] || fail "先核对 $failed 的部分变更，确认可重试后指定 FORGEFLOW_MIGRATION_RETRY=$failed"
  start=$((start - 1))
elif [[ -n "$RETRY" ]]; then
  fail '指定的重试文件与待核对的失败记录不符'
fi

# 新库使用随种子固化的版本。既有库未经确认时，既不猜测已经跑完，也不重放历史。
baseline_count=0
if (( ${#rows[@]} == 0 )); then
  seed=$(query "SELECT config_value FROM sys_config WHERE config_key='forgeflow.collaboration.migration.first' AND create_by='bootstrap'")
  if [[ -n "$seed" ]]; then
    [[ -z "$BASELINE" || "$BASELINE" == "$seed" ]] || fail '不能覆盖空库种子的起始版本'
    BASELINE="$seed"
  fi
  [[ -n "$BASELINE" ]] || fail '已有协作库未标记版本，请核实首条未执行脚本，设置 FORGEFLOW_MIGRATION_BASELINE 后重试'
  matches=0
  for i in "${!files[@]}"; do
    name="${files[i]##*/}"
    if [[ "$name" == "$BASELINE" || "$name" == "${BASELINE}_"* ]]; then
      matches=$((matches + 1))
      baseline_count=$i
    fi
  done
  (( matches == 1 )) || fail '起始版本缺失或不唯一，请使用完整的首条未执行文件名'
  start=$baseline_count
  log "首条增量 ${files[start]##*/}，此前 $baseline_count 个文件作为基线"
fi

if [[ "$DRY_RUN" == 0 ]]; then
  if [[ "$has_ledger" == 0 ]]; then mysql_run < "$LEDGER_SQL"; fi
  # 一个 InnoDB 语句提交完整基线。进程中断不会留下半份前缀。
  if (( baseline_count > 0 )); then
    values=()
    for ((i=0; i<baseline_count; i++)); do
      values+=("('${files[i]##*/}','${sums[i]}','baseline','db-migrate-v2')")
    done
    (IFS=,; query "INSERT INTO schema_migration(filename,checksum,status,applied_by) VALUES ${values[*]}")
  fi
else
  log 'DRY-RUN 只读检查'
fi

for ((i=start; i<${#files[@]}; i++)); do
  file="${files[i]}"
  name="${file##*/}"
  if [[ "$DRY_RUN" == 1 ]]; then log "DRY-RUN 将执行 $name"; continue; fi

  # MySQL DDL 可隐式提交。先用唯一键占位，只有本次抢到执行权才允许写入。
  if [[ "$name" == "$failed" ]]; then
    claimed=$(query "UPDATE schema_migration SET status='running',checksum='${sums[i]}',applied_at=NOW()
      WHERE filename='$name' AND status='failed'; SELECT ROW_COUNT()")
    [[ "$claimed" == 1 ]] || fail "$name 已有其他进程处理"
  else
    query "INSERT INTO schema_migration(filename,checksum,status,applied_by)
      VALUES ('$name','${sums[i]}','running','db-migrate-v2')"
  fi
  log "执行 $name"
  if ! mysql_run < "$file"; then
    query "UPDATE schema_migration SET status='failed' WHERE filename='$name' AND status='running'"
    fail "$name 执行失败，已停止。请核对部分变更后再重试"
  fi
  saved=$(query "UPDATE schema_migration SET status='applied',applied_at=NOW()
    WHERE filename='$name' AND status='running'; SELECT ROW_COUNT()")
  [[ "$saved" == 1 ]] || fail "$name 执行后未成功登记，请核对台账"
done

result=已执行
if [[ "$DRY_RUN" == 1 ]]; then result='DRY-RUN 将执行'; fi
log "$result $((${#files[@]} - start))，基线 $baseline_count，已登记 $((start - baseline_count))"
