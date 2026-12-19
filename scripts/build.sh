#!/usr/bin/env bash
# Full gate for ESPHome for Android, run inside the `build-box` distrobox:
#   unit tests -> Android lint (warnings are errors) -> debug + release APKs -> file size limit.
# Usage: scripts/build.sh [extra gradle args]   (e.g. -Plive for the live device test)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jdk=/usr/lib/jvm/java-21-openjdk-amd64

if [[ ! -e /run/.containerenv && -z "${CONTAINER_ID:-}" ]]; then
    exec distrobox enter build-box -- bash -lc "$(printf '%q ' "$root/scripts/build.sh" "$@")"
fi

cd "$root"
export JAVA_HOME="$jdk"
# ~/.gradle/gradle.properties may pin a host JDK; the box's JDK wins for this project.
./gradlew -Dorg.gradle.java.home="$jdk" --console=plain testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest assembleRelease "$@"

limit=1000
over=$(find app/src -name '*.kt' -exec wc -l {} + | awk -v l="$limit" '$2 != "total" && $1 > l')
if [[ -n "$over" ]]; then
    echo "files over $limit lines:" >&2
    echo "$over" >&2
    exit 1
fi
echo "gate passed"
