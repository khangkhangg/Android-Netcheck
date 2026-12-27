#!/usr/bin/env bash
# Writes the license text of every Go module inside libnettail.so to the app's assets.
set -euo pipefail
cd "$(dirname "$0")"
GO=${GO:-go}
out=../app/src/main/assets/tailscale-licenses.txt
mkdir -p "$(dirname "$out")"
{
    echo "Netcheck contains the open source code of Tailscale and AmneziaWG and the Go modules it needs."
    echo "Tailscale is a registered trademark of Tailscale Inc., which does not make or support Netcheck."
    printf '\n==== Go\n\n'
    cat "$("$GO" env GOROOT | tr '\\' /)/LICENSE"
    CGO_ENABLED=0 GOOS=android GOARCH=arm64 "$GO" list -deps -f '{{with .Module}}{{if not .Main}}{{.Path}} {{.Version}} {{.Dir}}{{end}}{{end}}' . |
        sort -u | while read -r path version dir; do
        printf '\n==== %s %s\n\n' "$path" "$version"
        find "${dir//\\//}" -maxdepth 1 \( -iname 'license*' -o -iname 'copying*' -o -iname 'notice*' -o -iname 'patents*' \) -type f -exec cat {} +
    done
} > "$out"
