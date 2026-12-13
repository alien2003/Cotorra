#!/usr/bin/env bash
# Runs ./gradlew with the given arguments up to four times (taken from NightBaseline, its ADR 0012): Maven Central and the Gradle plugin portal have
# answered 429 or failed the plugin resolution of a CI run. Used for the first Gradle invocation of a job, which
# resolves the build's plugins; the exit code is the last attempt's.
#
# A failed attempt is retried only when its output shows a network or repository failure (the patterns below), after
# 30 s, 90 s and 180 s (GRADLE_RETRY_PAUSES changes the list, in seconds). Any other failure (a broken build script)
# fails at once. Retries add --refresh-dependencies: Gradle records a module that a repository failed to serve as
# missing in its cache, and a retry without it would read that record instead of asking the repository again.
set -uo pipefail

read -r -a pauses <<< "${GRADLE_RETRY_PAUSES:-30 90 180}"
attempts=$((${#pauses[@]} + 1))
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

# Messages of a transient repository or network failure, as Gradle prints them.
transient='was not found in any of the following sources|Could not resolve plugin artifact|Could not resolve all|'
transient+='Could not GET|Could not HEAD|Could not download|Received status code (408|429|5[0-9][0-9])|'
transient+='Too Many Requests|Connection reset|Connection refused|Read timed out|Connect timed out|'
transient+='Remote host terminated the handshake|No route to host|Temporary failure in name resolution'

extra=()
status=1
for attempt in $(seq 1 "$attempts"); do
  ./gradlew --console=plain "$@" "${extra[@]}" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if ! grep -Eq "$transient" "$log"; then
    echo "::error::Gradle failed (exit $status) without a network or repository error; not retried."
    exit "$status"
  fi
  if [ "$attempt" -lt "$attempts" ]; then
    pause=${pauses[$((attempt - 1))]}
    echo "::warning::Gradle could not reach a repository (exit $status, attempt $attempt of $attempts); retrying in ${pause} s."
    # Diagnosis: the repository lines of the failed attempt and a direct request to Google Maven for the AGP marker.
    grep -E "Could not|status code|timed out|refused|reset|handshake|resolution" "$log" | head -20 || true
    curl -sS -o /dev/null -w "Google Maven AGP marker: HTTP %{http_code} in %{time_total} s\n" \
      "https://dl.google.com/android/maven2/com/android/application/com.android.application.gradle.plugin/maven-metadata.xml" || true
    sleep "$pause"
    # --info shows the repository request that failed on the next attempt.
    extra=(--refresh-dependencies --info)
  fi
done
exit "$status"
