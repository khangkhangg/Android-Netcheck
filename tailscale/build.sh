#!/usr/bin/env bash
# Builds app/src/main/jniLibs/*/libnettail.so. Needs Go 1.27.5 or later and the NDK of build.gradle.kts.
# Usage: ANDROID_NDK_HOME=... GO=/path/to/go bash tailscale/build.sh
set -euo pipefail
cd "$(dirname "$0")"
GO=${GO:-go}
clang=$(ls -d "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin | head -1)/clang

# Leaves out what Netcheck does not use. Without logtail nothing can be sent to log.tailscale.com.
omit="ace acme advertiseexitnode advertiseroutes appconnectors aws bird c2n cachenetmap captiveportal capture cli cliconndiag
clientmetrics clientupdate cloud colorable completion completion_scripts conn25 connreject dbus debug debugeventbus
debugportmapper desktop_sessions doctor drive exitnodehealth favorites flashappliance hujsonconf identityfederation iptables
kube linkspeed linuxdnsfight listenrawdisco logtail netlog networkmanager oauthkey osrouter peerapiserver portlist posture
qrcodes relayserver remoteconfig resolved routecheck runtimemetrics sdnotify serve serviceclientprefs ssh synology syslog
syspolicy systray taildrop tap tpm tundevstats unixsocketidentity useexitnode usermetrics wakeonlan webbrowser webclient"
tags=$(for f in $omit; do printf 'ts_omit_%s,' "$f"; done)

for target in arm64:aarch64:arm64-v8a amd64:x86_64:x86_64; do
    IFS=: read -r arch triple abi <<< "$target"
    out=../app/src/main/jniLibs/$abi/libnettail.so
    CGO_ENABLED=1 GOOS=android GOARCH=$arch CC="$clang --target=$triple-linux-android29" \
        "$GO" build -buildmode=c-shared -trimpath -buildvcs=false -tags "${tags%,}" \
        -ldflags "-s -w ${LDX:-} -extldflags=-Wl,-z,max-page-size=16384,-soname,libnettail.so" -o "$out" .
    rm -f "${out%.so}.h"
done
