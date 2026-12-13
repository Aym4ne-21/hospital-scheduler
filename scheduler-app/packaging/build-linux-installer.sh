#!/usr/bin/env bash
set -euo pipefail

TYPE="${1:-deb}"
APP_VERSION="${2:-1.0.0}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
REPO_ROOT="$(cd "${APP_DIR}/.." && pwd)"

if ! command -v jpackage >/dev/null 2>&1; then
  echo "ERROR: jpackage introuvable dans le PATH (JDK 17+ requis)." >&2
  exit 1
fi

echo "[jpackage] Compilation Maven et préparation de target/jpackage-input..."
cd "${REPO_ROOT}"
sh ./mvnw --batch-mode package -DskipTests -Pjpackage-input

INPUT_DIR="${APP_DIR}/target/jpackage-input"
MAIN_JAR="scheduler-app-1.0-SNAPSHOT.jar"
cp "${APP_DIR}/target/${MAIN_JAR}" "${INPUT_DIR}/${MAIN_JAR}"

DEST_DIR="${APP_DIR}/target/dist/linux/${TYPE}"
rm -rf "${DEST_DIR}"
mkdir -p "${DEST_DIR}"

JPACKAGE_ARGS=(
  --type "${TYPE}"
  --name "HospitalScheduler"
  --app-version "${APP_VERSION}"
  --vendor "Hospital Scheduler Team"
  --description "Hospital Appointment Scheduling and Optimization Suite"
  --input "${INPUT_DIR}"
  --main-jar "${MAIN_JAR}"
  --main-class "com.hospitalscheduler.Main"
  --dest "${DEST_DIR}"
  --java-options "-Xmx1024m"
)

if [[ "${TYPE}" == "deb" || "${TYPE}" == "rpm" ]]; then
  JPACKAGE_ARGS+=(--linux-shortcut --linux-menu-group "Science;MedicalSoftware;")
fi

echo "[jpackage] Génération du livrable Linux (${TYPE})..."
jpackage "${JPACKAGE_ARGS[@]}"

if [[ -f "${REPO_ROOT}/datasets/demo-6.json" ]]; then
  cp "${REPO_ROOT}/datasets/demo-6.json" "${DEST_DIR}/demo-6.json"
fi

echo "[jpackage] Terminé avec succès ! Livrable disponible dans : ${DEST_DIR}"
