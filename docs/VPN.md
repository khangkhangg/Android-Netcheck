# Your own VPN in Netcheck

Android allows 1 VPN at a time, and Netcheck uses that place to check traffic. So Netcheck runs the VPN itself, inside its own process. The switch is in Settings, VPN. Only one setup, or Tailscale, can be on.

WireGuard is a trademark of Jason A. Donenfeld, who does not make or support Netcheck.

## What works

- WireGuard servers, such as those in GL.iNet routers, and the `.conf` files of VPN services
- AmneziaWG servers, which GL.iNet calls obfuscation
- OpenVPN servers, with an `.ovpn` file that contains its certificates and keys

OpenVPN setups with a one-time code, a browser sign-in or a network bridge (tap) are not supported. IKEv2, L2TP and ping are not supported.

## How it works

- `tailscale/wireguard.go` uses [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go), which is plain WireGuard when the extra settings are missing.
- The C engine still decides about each connection first. Allowed traffic to the networks in `AllowedIPs` then goes to the relay in `tailscale/relay.go`, on `127.0.0.1` with a new secret at each start.
- While the server does not answer, traffic for the VPN stops. It never goes around the VPN. When the setup covers the whole internet and has no IPv6 address, Android stops IPv6.
- Name lookups go to the `DNS` servers of the setup. If a setup for the whole internet has none, they go to `9.9.9.9` through the VPN.
- The network the phone is in stays reachable, so printers and casting work. Other private networks go through the VPN.
- Netcheck's own list downloads do not use the VPN.
- Setups hold keys. They are in `no_backup/vpn`, which Android leaves out of backups and transfers.
- `PostUp` and similar commands in a file are ignored.

## OpenVPN

- `ovpn/netovpn.cpp` runs the official OpenVPN 3 library, and `ovpn/build.sh` downloads and builds it.
- The library gets one end of a socket pair instead of a VPN interface. `tailscale/pipe.go` reads the other end and gives it the same relay as WireGuard.
- Netcheck asks for the username, the password or the password of the key when the file needs them. They are saved in the setup file, so a Netcheck backup with a password contains them.
- The server sends the addresses, name servers and networks. Until its first answer, all traffic waits.
- Compression and old ciphers such as BF-CBC stay off, because they are not safe.

OpenVPN is a registered trademark of OpenVPN Inc., which does not make or support Netcheck.

## VPN services

`vpn/Services.kt` has one object for each company, and `vpn/VpnAccounts.kt` makes the web requests and saves the sign-in.

| Company | Source of the sign-in steps |
| --- | --- |
| AirVPN | [API page](https://airvpn.org/faq/api/), with the user's API key |
| AzireVPN | [API documentation](https://www.azirevpn.com/docs/api) |
| Private Internet Access | [manual-connections](https://github.com/pia-foss/manual-connections), MIT, also `res/raw/pia_ca.crt` |
| IVPN, experimental | [Android app](https://github.com/ivpn/android-app) |
| Mullvad, experimental | [App](https://github.com/mullvad/mullvadvpn-app) and its [API](https://api.mullvad.net/app/documentation/) |

- Passwords and account numbers are never saved. The sign-in token and the WireGuard key are in `no_backup/vpnaccounts`.
- The phone creates the WireGuard key, except for AirVPN, which sends a finished setup.
- Each connection is saved as a normal WireGuard setup, so a Netcheck backup with a password contains it.
- Sign-out removes the phone from AzireVPN, IVPN and Mullvad accounts. Mullvad accepts this only in the first 24 hours, because its token ends then.
