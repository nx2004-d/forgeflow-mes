#!/usr/bin/env bash
set -euo pipefail
umask 077

[[ ${GITHUB_ACTIONS:-} == true && ${GITHUB_EVENT_NAME:-} == workflow_dispatch && ${RUNNER_OS:-} == Linux ]] || {
  echo 'Run this entry point in the manual Ubuntu JDBC job.' >&2
  exit 1
}
[[ $GITHUB_RUN_ID =~ ^[0-9]+$ && $GITHUB_RUN_ATTEMPT =~ ^[0-9]+$ ]]
cd "$GITHUB_WORKSPACE"
project="forgeflow-collab-test-jdbc-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"
private=$(mktemp -d "${HOME}/forgeflow-jdbc.XXXXXXXX")
engine=(docker --host unix:///var/run/docker.sock)
compose=("${engine[@]}" compose --env-file /dev/null --project-directory "$PWD" -p "$project"
  -f compose.yaml -f infra/docker/compose.test.yaml -f "$private/mysql.yaml")

cat > "$private/mysql.yaml" <<'YAML'
services:
  mysql:
    command: ["--log-bin-trust-function-creators=1"]
    ports: ["127.0.0.1:39306:3306"]
YAML
# Compose requires its interpolation values even when starting the database alone.
export LOCAL_DB_NAME=forgeflow_test LOCAL_WEB_PORT=49082 LOCAL_API_PORT=49080
for key in LOCAL_DB_PASSWORD LOCAL_MYSQL_ROOT_PASSWORD LOCAL_ADMIN_PASSWORD LOCAL_TOKEN_SECRET; do
  secret=$(openssl rand -hex 16)
  printf '::add-mask::%s\n' "$secret"
  export "$key=$secret"
done
unset secret
[[ -z $("${engine[@]}" ps -aq --filter "label=com.docker.compose.project=$project") ]]
[[ -z $("${engine[@]}" volume ls -q --filter "label=com.docker.compose.project=$project") ]]
cleanup() {
  "${compose[@]}" down -v --remove-orphans > "$private/cleanup.log" 2>&1 || echo 'Runner disposal will remove remaining job resources.' >&2
  rm -rf -- "$private"
}
trap cleanup EXIT

echo 'Starting dedicated MySQL and checking its identity'
"${compose[@]}" up -d --wait --wait-timeout 180 mysql > "$private/start.log" 2>&1
db=$("${compose[@]}" ps -q mysql)
[[ $("${engine[@]}" inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' "$db") == "$project" ]]
[[ $("${compose[@]}" port mysql 3306) == '127.0.0.1:39306' ]]
query() {
  "${engine[@]}" exec "$db" sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --protocol=TCP -h 127.0.0.1 -u "$MYSQL_USER" -D "$MYSQL_DATABASE" -Ns -e "$1"' sh "$1"
}
[[ $(query 'SELECT DATABASE()') == forgeflow_test ]]
[[ $(query 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()') == 0 ]]
server_uuid=$(query 'SELECT @@server_uuid')
[[ $server_uuid =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
export FORGEFLOW_TEST_SERVER_UUID="$server_uuid"

echo 'Building the bootstrap CLI and migrating the empty schema'
export MAVEN_OPTS='-Xmx1024m -Dfile.encoding=UTF-8'
reactor=(mvn -B -ntp -f backend/pom.xml -pl forgeflow-admin -am)
"${reactor[@]}" -DskipTests clean package > "$private/bootstrap-build.log" 2>&1
FORGEFLOW_DB_PASSWORD="$LOCAL_DB_PASSWORD" FORGEFLOW_ADMIN_PASSWORD="$LOCAL_ADMIN_PASSWORD" \
  java -Dloader.main=com.forgeflow.tools.DatabaseBootstrapCli -cp backend/forgeflow-admin/target/forgeflow-admin.jar \
  org.springframework.boot.loader.PropertiesLauncher --ensure --host 127.0.0.1 --port 39306 \
  --database forgeflow_test --user forgeflow_local --schema backend/sql/forgeflow_schema.sql \
  --seed backend/sql/bootstrap/forgeflow_standard_seed.sql > "$private/bootstrap.log" 2>&1
"${compose[@]}" run --no-deps --rm -T db-migrate > "$private/migrate.log" 2>&1
migrations=(backend/sql/migrations/*.sql)
[[ $(query "SELECT COUNT(*) FROM schema_migration WHERE status IN ('baseline','applied')") == "${#migrations[@]}" ]]
[[ $(query 'SELECT @@server_uuid') == "$server_uuid" ]]

url='jdbc:mysql://127.0.0.1:39306/forgeflow_test?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai'
for group in FLOW BATCH WORKSHOP PACKAGING_HANDOFF PLATING_TASK COATING_PROOF PRINTING_HANDOFF ROUTING STAGE_EXCEPTION STAMPING_PHOTO; do
  export "FORGEFLOW_${group}_TEST_URL=$url" "FORGEFLOW_${group}_TEST_USER=forgeflow_local" "FORGEFLOW_${group}_TEST_PASSWORD=$LOCAL_DB_PASSWORD"
done
for key in BATCH_TEST_ARTWORK_DIR BATCH_TEST_EVIDENCE_DIR ORDER_TEST_ARTWORK_DIR COLORING_TEST_EVIDENCE_DIR \
  PACKAGING_HANDOFF_TEST_EVIDENCE COATING_PROOF_TEST_EVIDENCE STAMPING_PHOTO_TEST_EVIDENCE; do
  mkdir "$private/$key"
  export "FORGEFLOW_${key}=$private/$key"
done

echo 'Running the Maven reactor against the pinned database'
reactor_status=0
"${reactor[@]}" -DforkCount=1 -DreuseForks=true -DargLine=-Xmx768m test > "$private/reactor.log" 2>&1 || reactor_status=$?
# Only aggregate counts and test names leave the disposable runner. Test XML may contain environment properties.
python3 - <<'PY'
from collections import Counter
import os
from pathlib import Path
from xml.etree import ElementTree

counts = Counter()
skipped, failed = [], []
required = 'com.forgeflow.mes.order.WorkshopAlertMysqlTest'
required_cases = []
for report in sorted(Path('backend').glob('*/target/surefire-reports/TEST-*.xml')):
    for case in ElementTree.parse(report).iter('testcase'):
        status = next((tag for tag in ('error', 'failure', 'skipped') if case.find(tag) is not None), 'passed')
        counts[status] += 1
        name = f"{case.get('classname')}.{case.get('name')}"
        if status == 'skipped':
            skipped.append(name)
        if status in ('error', 'failure'):
            failed.append(name)
        if case.get('classname') == required:
            required_cases.append(status)

lines = ['### Isolated JDBC reactor', '',
         f"Executed {sum(counts.values()) - counts['skipped']}, passed {counts['passed']}, "
         f"failed {counts['failure']}, errors {counts['error']}, skipped {counts['skipped']}.",
         f"{required}: {required_cases.count('passed')} passed of {len(required_cases)} reported."]
for title, cases in [('Failed or errored', failed), ('Skipped', skipped)]:
    if cases:
        lines += ['', title, ''] + [f'- `{name}`' for name in cases]
summary = '\n'.join(lines) + '\n'
print(summary)
with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as handle:
    handle.write(summary)
if failed or not required_cases or any(state != 'passed' for state in required_cases):
    raise SystemExit('The JDBC suite did not complete successfully.')
PY
if (( reactor_status != 0 )); then
  echo "Maven exited with status $reactor_status." >&2
  exit "$reactor_status"
fi
