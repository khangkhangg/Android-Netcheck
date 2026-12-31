#!/usr/bin/env bash
# Builds app/src/main/jniLibs/*/libnetovpn.so. Needs the NDK of build.gradle.kts and the CMake of the Android SDK.
# Usage: ANDROID_NDK_HOME=... CMAKE=/path/to/cmake WORK=/folder/for/downloads bash ovpn/build.sh
set -euo pipefail
cd "$(dirname "$0")"
here=$PWD
cmake=${CMAKE:-cmake}
deps=${WORK:-$here/build}/deps
mkdir -p "$deps"

fetch() { # name url sha256
    [ -d "$deps/$1" ] && return
    curl -fsSL -o "$deps/$1.tar" "$2"
    echo "$3  $deps/$1.tar" | sha256sum -c --quiet
    mkdir -p "$deps/$1.new"
    (cd "$deps" && tar xf "$1.tar" -C "$1.new" --strip-components 1) # GNU tar reads C: as a host
    if [ "$1" = asio ]; then
        for p in "$deps"/openvpn3/deps/asio/patches/*.patch; do patch -s -p1 -d "$deps/asio.new" < "$p"; done
    fi
    mv "$deps/$1.new" "$deps/$1"
}
G=https://github.com
fetch openvpn3 $G/OpenVPN/openvpn3/archive/refs/tags/release/3.11.9.tar.gz 18cff8ea50407d0c48aa4826d118ac6bd9a5a932bf21aff8874ecf769b395bbe
fetch asio $G/chriskohlhoff/asio/archive/refs/tags/asio-1-24-0.tar.gz cbcaaba0f66722787b1a7c33afe1befb3a012b5af3ad7da7ff0f6b8c9b7a8a5b
fetch mbedtls $G/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.8/mbedtls-3.6.8.tar.bz2 bc54b818e87f49c0b3281dd85d24adaede0e63b4e822e3fbd49c005a38b9595b
fetch lz4 $G/lz4/lz4/archive/refs/tags/v1.10.0.tar.gz 537512904744b35e232912055ccf8ec66d768639ff3abe5788d90d792ec5f48b
fetch jsoncpp $G/open-source-parsers/jsoncpp/archive/refs/tags/1.9.6.tar.gz f93b6dd7ce796b13d02c108bc9f79812245a82e577581c4c9aabe57075c90ea2
fetch xxhash $G/Cyan4973/xxHash/archive/refs/tags/v0.8.3.tar.gz aae608dfe8213dfd05d909a57718ef82f30722c392344583d3f39050c7f29a80

for abi in ${ABIS:-arm64-v8a x86_64}; do
    out=$deps/../$abi
    "$cmake" -S . -B "$out" -G Ninja -DCMAKE_MAKE_PROGRAM="$(command -v "${NINJA:-ninja}")" \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-29 -DCMAKE_BUILD_TYPE=Release -DDEPS="$deps"
    "$cmake" --build "$out" --target netovpn
    strip=$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-strip* | head -1)
    "$strip" -o "../app/src/main/jniLibs/$abi/libnetovpn.so" "$out/libnetovpn.so"
done

{
    echo "Netcheck contains OpenVPN 3 and the libraries it needs. ovpn/build.sh has the address of each source."
    echo "OpenVPN is a registered trademark of OpenVPN Inc., which does not make or support Netcheck."
    for f in openvpn3/LICENSE.md openvpn3/LICENSES/MPL-2.0.txt asio/asio/LICENSE_1_0.txt mbedtls/LICENSE \
        lz4/lib/LICENSE jsoncpp/LICENSE xxhash/LICENSE; do
        printf '\n==== %s\n\n' "$f"
        cat "$deps/$f"
    done
} > ../app/src/main/assets/openvpn-licenses.txt
