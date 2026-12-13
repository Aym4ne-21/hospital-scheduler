#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
APP_JAR="scheduler-app/target/scheduler-app-1.0-SNAPSHOT.jar"
if [[ ! -f "$APP_JAR" || ! -d scheduler-app/target/jpackage-input ]]; then
  sh ./mvnw --batch-mode --no-transfer-progress -DskipTests -Pjpackage-input package
fi
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
exec "$JAVA_BIN" -cp "$APP_JAR:scheduler-app/target/jpackage-input/*" com.hospitalscheduler.Main "$@"
