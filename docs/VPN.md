# Your own VPN in Netcheck

Android allows 1 VPN at a time, and Netcheck uses that place to check traffic. So Netcheck runs the VPN itself, inside its own process. The switch is in Settings, VPN. Only one setup, or Tailscale, can be on.

WireGuard is a trademark of Jason A. Donenfeld, who does not make or support Netcheck.

## What works

- WireGuard servers, such as those in GL.iNet routers, and the `.conf` files of VPN services
- AmneziaWG servers, which GL.iNet calls obfuscation

OpenVPN, IKEv2, L2TP and ping are not supported.

## How it works

- `tailscale/wireguard.go` uses [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go), which is plain WireGuard when the extra settings are missing.
- The C engine still decides about each connection first. Allowed traffic to the networks in `AllowedIPs` then goes to the relay in `tailscale/relay.go`, on `127.0.0.1` with a new secret at each start.
- While the server does not answer, traffic for the VPN stops. It never goes around the VPN. When the setup covers the whole internet and has no IPv6 address, Android stops IPv6.
- Name lookups go to the `DNS` servers of the setup. If a setup for the whole internet has none, they go to `9.9.9.9` through the VPN.
- The network the phone is in stays reachable, so printers and casting work. Other private networks go through the VPN.
- Netcheck's own list downloads do not use the VPN.
- Setups hold keys. They are in `no_backup/vpn`, which Android leaves out of backups and transfers.
- `PostUp` and similar commands in a file are ignored.
