#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
command -v "$JAVA_BIN" >/dev/null || { echo 'Install JDK 17 and set JAVA_HOME before launching.' >&2; exit 1; }
# Incremental compilation keeps the launcher current after pulling source changes.
sh ./mvnw --batch-mode --no-transfer-progress -DskipTests -Pjpackage-input package
exec "$JAVA_BIN" -cp 'scheduler-app/target/scheduler-app-1.0-SNAPSHOT.jar:scheduler-app/target/jpackage-input/*' com.hospitalscheduler.Main "$@"
