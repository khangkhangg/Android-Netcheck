# Tailscale in Netcheck

Netcheck runs a Tailscale node inside its own process, because Android allows one VPN at a time. The switch is in Settings and is off by default. While it is off, the library is not loaded and nothing contacts Tailscale.

Tailscale is a registered trademark of Tailscale Inc., which does not make or support Netcheck.

## How it works

- `tailscale/` holds the Go code, also for [WireGuard](VPN.md). It uses `tsnet` without a tun device.
- The C engine still decides about each connection first. Allowed TCP to `100.64.0.0/10` or `fd7a:115c:a1e0::/48` then goes to a SOCKS5 port on `127.0.0.1`.
- UDP goes to a small relay on the same port number. Each datagram starts with the secret and the real destination.
- The secret is new at each start, so other apps on the phone cannot use the port.
- Names of the user's own network, such as `nas.tail1.ts.net`, are answered by Tailscale. All other names go to the phone's normal DNS server.
- The key is in `no_backup/tailscale`, which Android leaves out of backups and transfers. "Sign out" removes it.
- Connections from other devices into the phone are refused.

## What Tailscale's servers receive

They receive the account, the device name, the system version, the public keys, and the phone's network addresses. Relay servers carry encrypted traffic when 2 devices cannot connect directly. The log upload to `log.tailscale.com` is left out of the build.

## Not supported

Ping, exit nodes, subnet routes, Taildrop, Tailscale SSH and names of devices shared from other networks are not supported. Names also fail in apps that use their own encrypted DNS.

## Build

1. Install Go 1.27.5 or later and the NDK version in `app/build.gradle.kts`.
2. Run `ANDROID_NDK_HOME=... GO=... bash tailscale/build.sh`.
3. Run `GO=... bash tailscale/licenses.sh`. It writes all license texts to `app/src/main/assets/tailscale-licenses.txt`.

To update, run `go get tailscale.com@latest && go mod tidy && go test .` in `tailscale/`, then the steps above. Tailscale publishes security fixes often, so check each month.
