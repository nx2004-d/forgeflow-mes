#!/bin/sh
set -eu

: "${FORGEFLOW_DB_NAME:?Set FORGEFLOW_DB_NAME to the collaboration database}"
: "${FORGEFLOW_DB_USER:?Set FORGEFLOW_DB_USER to the collaboration database user}"
: "${FORGEFLOW_DB_PASSWORD:?Set FORGEFLOW_DB_PASSWORD to the collaboration database password}"
: "${FORGEFLOW_ADMIN_PASSWORD:?Set FORGEFLOW_ADMIN_PASSWORD to the initial local admin password}"

case "$FORGEFLOW_DB_NAME" in
    forgeflow_dev|forgeflow_test) ;;
    *) printf '%s\n' 'Database initialization requires forgeflow_dev or forgeflow_test.' >&2; exit 1 ;;
esac

if [ "$FORGEFLOW_DB_USER" != forgeflow_local ]; then
    printf '%s\n' 'Database initialization requires the forgeflow_local account.' >&2
    exit 1
fi

exec java -Dloader.main=com.forgeflow.tools.DatabaseBootstrapCli \
    -cp /app/forgeflow-admin.jar org.springframework.boot.loader.PropertiesLauncher \
    --ensure --host mysql --port 3306 --database "$FORGEFLOW_DB_NAME" --user "$FORGEFLOW_DB_USER" \
    --schema /app/sql/forgeflow_schema.sql --seed /app/sql/bootstrap/forgeflow_standard_seed.sql
