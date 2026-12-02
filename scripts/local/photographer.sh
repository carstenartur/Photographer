#!/usr/bin/env bash
set -euo pipefail

photographer_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
photographer_jar="${PHOTOGRAPHER_JAR:-$photographer_dir/focusstack.jar}"
photographer_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if [[ ! -f "$photographer_jar" ]]; then
  printf '%s\n' 'Place focusstack.jar beside this launcher, or set PHOTOGRAPHER_JAR.' >&2
  exit 1
fi
if ! photographer_version="$("$photographer_java" -version 2>&1)"; then
  printf '%s\n' 'Java 25 or newer is required. Install Java or configure JAVA_HOME.' >&2
  exit 1
fi
photographer_major="$(printf '%s\n' "$photographer_version" | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -n 1)"
if [[ -z "$photographer_major" || "$photographer_major" -lt 25 ]]; then
  printf '%s\n' 'Java 25 or newer is required.' >&2
  exit 1
fi
export PHOTOGRAPHER_DATA_DIR="${PHOTOGRAPHER_DATA_DIR:-$photographer_dir/data}"
mkdir -p -- "$PHOTOGRAPHER_DATA_DIR"
if [[ -z "${FOCUSSTACK_SECURITY_ADMIN_PASSWORD:-}" ]]; then
  if [[ ! -t 0 ]]; then
    printf '%s\n' 'Set FOCUSSTACK_SECURITY_ADMIN_PASSWORD for a non-interactive start.' >&2
    exit 1
  fi
  read -r -s -p 'Local admin password: ' FOCUSSTACK_SECURITY_ADMIN_PASSWORD
  printf '\n'
fi
export FOCUSSTACK_SECURITY_ADMIN_PASSWORD
printf '%s\n' 'Open http://127.0.0.1:8080 and sign in as admin.'
exec "$photographer_java" -jar "$photographer_jar" --spring.profiles.active=local "$@"
