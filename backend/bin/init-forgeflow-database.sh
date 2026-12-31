#!/usr/bin/env bash

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BOOTSTRAP_CLASS="BOOT-INF/classes/com/forgeflow/tools/DatabaseBootstrapCli.class"
BACKEND_JAR="$PROJECT_DIR/forgeflow-admin/target/forgeflow-admin.jar"

find_command() {
  local explicit="$1"
  local fallback="$2"
  local name="$3"
  if [[ -n "$explicit" && -x "$explicit" ]]; then
    printf '%s\n' "$explicit"
  elif [[ -x "$fallback" ]]; then
    printf '%s\n' "$fallback"
  else
    command -v "$name" 2>/dev/null || true
  fi
}

JAVA_BIN="$(find_command "${FORGEFLOW_JAVA_BIN:-}" "$HOME/.local/devtools/jdk-8/bin/java" java)"
JAR_BIN="$(find_command "${FORGEFLOW_JAR_BIN:-}" "$HOME/.local/devtools/jdk-8/bin/jar" jar)"
MAVEN_BIN="$(find_command "${FORGEFLOW_MAVEN_BIN:-}" "$HOME/.local/devtools/maven/bin/mvn" mvn)"

if [[ -z "$JAVA_BIN" ]]; then
  echo "Java was not found. Install JDK 8 or set FORGEFLOW_JAVA_BIN." >&2
  exit 1
fi

needs_build=true
if [[ -f "$BACKEND_JAR" && -n "$JAR_BIN" ]]; then
  jar_entries="$("$JAR_BIN" tf "$BACKEND_JAR")"
  if grep -Fxq "$BOOTSTRAP_CLASS" <<< "$jar_entries"; then
    needs_build=false
  fi
fi

if [[ "$needs_build" == true ]]; then
  if [[ -z "$MAVEN_BIN" ]]; then
    echo "Maven was not found. Install Maven or set FORGEFLOW_MAVEN_BIN." >&2
    exit 1
  fi
  echo "Building FORGEFLOW backend tools..."
  (cd "$PROJECT_DIR" && "$MAVEN_BIN" clean package -DskipTests)
fi

cd "$PROJECT_DIR"
exec "$JAVA_BIN" \
  -Dloader.main=com.forgeflow.tools.DatabaseBootstrapCli \
  -cp "$BACKEND_JAR" \
  org.springframework.boot.loader.PropertiesLauncher \
  "$@"
