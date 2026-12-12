#!/usr/bin/env bash
# The isolated paired source job's separate 2 GiB Kotlin heap ran out of
# memory in :app:compileDebugKotlin. Use a single bounded compiler JVM there.
# This helper is not a release, a runtime or an Android SDK build entry point.
set -euo pipefail

compiler=(--max-workers=2)
if [[ "${GITHUB_REF_NAME:-}" == dot/nexus-native-genesis-pair-20261212 ||
      "${GITHUB_REF_NAME:-}" == dot/nexus-native-foreground-20261212 ||
      "${GITHUB_REF_NAME:-}" == dot/nexus-control-library-issue19-20261212 ]]; then
    total_kib="$(awk '$1 == "MemTotal:" {print $2; exit}' /proc/meminfo)"
    [[ "$total_kib" =~ ^[0-9]+$ ]]
    for limit_file in /sys/fs/cgroup/memory.max /sys/fs/cgroup/memory/memory.limit_in_bytes; do
        [[ -r "$limit_file" ]] || continue
        read -r limit <"$limit_file"
        if [[ "$limit" =~ ^[0-9]{1,16}$ ]] && (( limit / 1024 < total_kib )); then
            total_kib=$((limit / 1024))
        fi
    done
    if (( total_kib < 6 * 1024 * 1024 )); then
        echo 'Insufficient hosted memory for the isolated paired source compiler; limit is 6 GiB or more.' >&2
        exit 1
    fi
    compiler=(--max-workers=1 '-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8' '-Pkotlin.compiler.execution.strategy=in-process')
    printf 'Paired source compilation uses one 4 GiB JVM (%s KiB runner limit).\n' "$total_kib"
fi

exec gradle --no-daemon "${compiler[@]}" -PnexusSourceVerification=true "$@"
