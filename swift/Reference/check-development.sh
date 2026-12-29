#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
slf4j=${SLF4J_API:-"$HOME/.m2/repository/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar"}
sources=$(printf '%s:' canon-cr3-*/src/main/java)
javac -proc:none -cp "$slf4j" -sourcepath "${sources%:}" -d "$classes" swift/Reference/DevelopmentReference.java
java -Djava.awt.headless=true -cp "$classes:$slf4j" DevelopmentReference
