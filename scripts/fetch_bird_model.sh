#!/usr/bin/env bash
# Explicit setup only. Keep the model outside the source tree and Docker context.
set -euo pipefail
destination=${1:?Supply a destination filename for YOLOX-Nano}
expected=c789161ed43c8269fcd4e67c67eeeb4e80c622da2eb296a20bc6007bd18a0b7d
url=https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_nano.onnx

verify() {
    python3 - "$1" "$expected" <<'PY'
import hashlib, pathlib, sys
p = pathlib.Path(sys.argv[1])
if p.stat().st_size != 3659407 or hashlib.sha256(p.read_bytes()).hexdigest() != sys.argv[2]:
    sys.exit("Unexpected YOLOX-Nano file size or SHA-256")
PY
}

if [[ -e "$destination" ]]; then
    verify "$destination"
    exit 0
fi
mkdir -p "$(dirname "$destination")"
tmp=$(mktemp "$destination.XXXXXXXX")
trap 'rm -f "$tmp"' EXIT
curl --proto '=https' --proto-redir '=https' -fsSL --retry 3 --max-time 120 --max-filesize 3659407 -o "$tmp" "$url"
verify "$tmp"
chmod 644 "$tmp"
ln "$tmp" "$destination"
