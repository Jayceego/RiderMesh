#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -f gradle/wrapper/gradle-wrapper.jar ] && [ -f gradlew ]; then
  echo "Gradle wrapper already present."
  exit 0
fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
url="https://services.gradle.org/distributions/gradle-8.9-bin.zip"
curl -fL "$url" -o "$tmp/gradle.zip"
expected="$(curl -fsSL "$url.sha256" | tr -d '[:space:]')"
actual="$(shasum -a 256 "$tmp/gradle.zip" | awk '{print $1}')"
if [ "$expected" != "$actual" ]; then echo "Gradle SHA-256 mismatch." >&2; exit 1; fi
unzip -q "$tmp/gradle.zip" -d "$tmp"
# Generate the wrapper in a minimal temporary Gradle project so that SDK setup
# is not required until the actual app build.
mkdir "$tmp/wrapper"
printf "rootProject.name = 'wrapper-bootstrap'\n" > "$tmp/wrapper/settings.gradle"
"$tmp/gradle-8.9/bin/gradle" -p "$tmp/wrapper" wrapper --gradle-version 8.9 --distribution-type bin --gradle-distribution-sha256-sum "$expected"
cp "$tmp/wrapper/gradlew" "$tmp/wrapper/gradlew.bat" .
mkdir -p gradle
cp -R "$tmp/wrapper/gradle/wrapper" gradle/
chmod +x gradlew
echo "Gradle wrapper ready. Open this android directory in Android Studio."
