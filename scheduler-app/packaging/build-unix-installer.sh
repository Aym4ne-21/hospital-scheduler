#!/usr/bin/env bash
set -euo pipefail
platform="${1:?Specify linux or macos}"
shift
case "$platform" in
  linux) [[ $(uname -s) == Linux ]] || { echo 'Build Linux packages on Linux.' >&2; exit 1; }; default_type=deb; native=linux ;;
  macos) [[ $(uname -s) == Darwin ]] || { echo 'Build macOS packages on macOS.' >&2; exit 1; }; default_type=dmg; native=mac ;;
  *) echo 'Unsupported packaging platform.' >&2; exit 2 ;;
esac
type="${1:-$default_type}"
version="${2:-1.0.0}"
case "$platform:$type" in linux:app-image|linux:deb|linux:rpm|macos:app-image|macos:dmg|macos:pkg) ;; *) echo 'Unsupported package type.' >&2; exit 2 ;; esac
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo 'Use a numeric MAJOR.MINOR.PATCH version.' >&2; exit 2; }
repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo_root"
if [[ -z ${JAVA_HOME:-} ]]; then
  JAVA_HOME="$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^[[:space:]]*java.home = //p')"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
command -v jpackage >/dev/null || { echo 'Install JDK 17 with jpackage.' >&2; exit 1; }
[[ $(jpackage --version) == 17.* ]] || { echo 'Packaging requires JDK 17.' >&2; exit 1; }
if [[ ${HOSPITAL_USE_VERIFIED_BUILD:-0} != 1 ]]; then
  sh ./mvnw --batch-mode --no-transfer-progress -Pquality,jpackage-input clean verify
fi
input="$repo_root/scheduler-app/target/jpackage-input"
main_jar=scheduler-app-1.0-SNAPSHOT.jar
[[ -d "$input" && -f "scheduler-app/target/$main_jar" ]] || { echo 'Build runtime input first.' >&2; exit 1; }
# Maven selects JavaFX natives for this machine's OS and JDK architecture.
compgen -G "$input/javafx-graphics-*-$native*.jar" >/dev/null || { echo 'JavaFX native libraries for this OS are missing.' >&2; exit 1; }
cp "scheduler-app/target/$main_jar" "$input/$main_jar"
destination="$repo_root/scheduler-app/target/dist/$platform/$type"
[[ ! -e "$destination" ]] || { echo "Output already exists: $destination. Move it or remove it before rebuilding." >&2; exit 1; }
mkdir -p "$destination"
args=(--type "$type" --name HospitalScheduler --app-version "$version" --vendor 'Hospital Scheduler Team'
  --description 'Hospital appointment scheduling and optimization' --input "$input" --main-jar "$main_jar"
  --main-class com.hospitalscheduler.Main --dest "$destination" --java-options -Xmx1024m)
case "$type" in
  deb|rpm) args+=(--linux-shortcut --linux-menu-group 'Science;MedicalSoftware;') ;;
esac
if [[ "$platform" == macos ]]; then
  args+=(--mac-package-identifier com.hospitalscheduler.desktop --mac-package-name HospitalSched)
fi
jpackage "${args[@]}"
cp README.md "$destination/INSTALLATION.md"
cp datasets/realistic-hospital-week.json "$destination/realistic-hospital-week.json"
printf 'Created %s package in %s\n' "$type" "$destination"
