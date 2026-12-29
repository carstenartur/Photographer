#!/usr/bin/env bash
# Recompute the reference values in FocusTests with only a JDK (21+).
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
service=app/src/main/java/com/photographer/focusstack/analysis/service
# Extract the exact nested mode enum so the Spring service and storage layer
# need not be built. All processing classes compile unchanged.
{
  sed -n '/^package /p' "$service/SeriesProcessor.java"
  echo 'final class SeriesProcessor {'
  sed -n '/public enum Mode /p' "$service/SeriesProcessor.java"
  echo '}'
} > "$work/SeriesProcessor.java"
face=face-analysis-core/src/main/java/com/photographer/focusstack/face/analysis
javac -d "$work" "$work/SeriesProcessor.java" swift/Reference/FocusReference.java \
  "$face"/Portrait{Face,FocusStack,Exposure,Fusion,Samples,Motion}.java \
  "$service"/{FocusPlanes,FocusRegistration,LocalFocusRegistration,DepthRefocus,MetricDepth}.java
java -Djava.awt.headless=true -cp "$work" com.photographer.focusstack.analysis.service.FocusReference
