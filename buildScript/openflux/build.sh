#!/usr/bin/env bash
set -euo pipefail
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
root=$(cd "$script_dir/../.." && pwd)
output=${1:-"$root/app/libs/openflux.aar"}
output=$(realpath -m "$output")
revision=edcf77a1848a72370cfba9f346d3b897b61e7e7d
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
core="$temp/OpenFlux"
git init -q "$core"
git -C "$core" fetch -q --depth 1 https://github.com/p1neappleXpress/OpenFlux.git "$revision"
git -C "$core" checkout -q FETCH_HEAD

mkdir "$temp/bridge" "$temp/aar"
cp "$script_dir/main.go" "$temp/bridge/"
cd "$temp/bridge"
cat > go.mod <<'MOD'
module openflux-nekobox

go 1.26.6

require (
    github.com/p1neappleXpress/OpenFlux v0.0.0
    openflux-mobile v0.0.0
)

replace github.com/p1neappleXpress/OpenFlux => ../OpenFlux
replace openflux-mobile => ../OpenFlux/mobile
MOD
export GOTOOLCHAIN=go1.26.6 CGO_ENABLED=0
go mod tidy
build_android() {
    local arch=$1 abi=$2
    shift 2
    mkdir -p "$temp/aar/jni/$abi"
    env GOOS=android GOARCH="$arch" "$@" go build -buildvcs=false -trimpath \
        -ldflags='-s -w -checklinkname=0' -o "$temp/aar/jni/$abi/libopenflux_exec.so" .
}
build_android arm64 arm64-v8a
if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
    for clang in "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/x86_64-linux-android21-clang; do
        if [[ -x "$clang" ]]; then
            build_android amd64 x86_64 CGO_ENABLED=1 CC="$clang"
            break
        fi
    done
fi
cd "$temp/aar"
mkdir -p assets/openflux
cp "$core/LICENSE" assets/openflux/LICENSE
cp "$core/NOTICE" assets/openflux/NOTICE
printf '%s\n' '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="io.nekohasekai.openflux.nativebridge"/>' > AndroidManifest.xml
mkdir -p "$(dirname "$output")"
zip -q -r "$temp/openflux.aar" AndroidManifest.xml assets jni
mv -- "$temp/openflux.aar" "$output"
