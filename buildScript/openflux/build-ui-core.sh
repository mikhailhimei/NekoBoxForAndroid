#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
export GOTOOLCHAIN=go1.26.6
export GOFLAGS="${GOFLAGS:-} -buildvcs=false"
mobile_version=v0.0.0-20260908204917-8b95e45f8d3e
mobile_source=$(go mod download -json "golang.org/x/mobile@$mobile_version" | python3 -c 'import json,sys; print(json.load(sys.stdin)["Dir"])')
cp -R "$mobile_source" "$temp/mobile"
chmod -R u+w "$temp/mobile"

# NekoBox's sing-box already owns go.Seq and libgojni.so.
# Give this second gomobile runtime its own Java and JNI names.
python3 - "$temp/mobile" <<'PY'
import sys
from pathlib import Path

root = Path(sys.argv[1])
replacements = (
    (b'Java_go_', b'Java_ofnative_'),
    (b'go/Seq', b'ofnative/Seq'),
    (b'go.Seq', b'ofnative.Seq'),
    (b'go.Universe', b'ofnative.Universe'),
    (b'package go;', b'package ofnative;'),
    (b'return "go"', b'return "ofnative"'),
    (b'"java", "go", javaFile', b'"java", "ofnative", javaFile'),
    (b'gojni', b'openfluxjni'),
)
for part in ("bind", "cmd/gobind", "cmd/gomobile"):
    for file in (root / part).rglob("*"):
        if not file.is_file() or "testdata" in file.parts:
            continue
        before = file.read_bytes()
        after = before
        for old, new in replacements:
            after = after.replace(old, new)
        if after != before:
            file.write_bytes(after)
PY
(cd "$temp/mobile" && GOBIN="$temp/bin" go install ./cmd/gomobile ./cmd/gobind)
export PATH="$temp/bin:$PATH"
export GOBIND="$temp/bin/gobind"

git init -q "$temp/OpenFlux"
git -C "$temp/OpenFlux" fetch -q --depth 1 https://github.com/p1neappleXpress/OpenFlux.git edcf77a1848a72370cfba9f346d3b897b61e7e7d
git -C "$temp/OpenFlux" checkout -q FETCH_HEAD
mkdir -p "$root/app/libs" "$root/openflux-android/libs"
(
    cd "$temp/OpenFlux/mobile"
    go mod edit "-replace=golang.org/x/mobile=$temp/mobile"
    gomobile bind -target=android -androidapi=26 -javapkg=io.openflux.bridge \
        -ldflags="-checklinkname=0 -s -w" -o "$temp/openflux-ui-native.aar" .
)
unzip -p "$temp/openflux-ui-native.aar" classes.jar > "$root/openflux-android/libs/bridge.jar"
zipinfo -1 "$root/openflux-android/libs/bridge.jar" | grep '^ofnative/Seq.class$'
zipinfo -1 "$temp/openflux-ui-native.aar" | grep 'jni/arm64-v8a/libopenfluxjni.so'
mv "$temp/openflux-ui-native.aar" "$root/app/libs/"
