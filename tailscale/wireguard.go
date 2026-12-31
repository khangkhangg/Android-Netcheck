package main

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/json"
	"net"
	"net/netip"
	"strconv"
	"strings"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	wg "github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// tunnel is one WireGuard client. AmneziaWG is WireGuard with extra settings,
// which GL.iNet routers call obfuscation, so one library serves both.
type tunnel struct {
	relay
	dev *wg.Device
	net *netstack.Net
}

type tunnelConfig struct {
	Addresses []netip.Addr `json:"addresses"`
	MTU       int          `json:"mtu"`
	Settings  string       `json:"settings"` // in the format of the wg "set" command
}

func startTunnel(config []byte) (_ *tunnel, err error) {
	var c tunnelConfig
	if err := json.Unmarshal(config, &c); err != nil {
		return nil, err
	}
	dev, stack, err := netstack.CreateNetTUN(c.Addresses, nil, c.MTU)
	if err != nil {
		return nil, err
	}
	t := &tunnel{relay: newRelay(), net: stack}
	t.dialTCP = func(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
		return stack.DialContextTCPAddrPort(ctx, dst)
	}
	t.dialUDP = func(dst netip.AddrPort) (net.Conn, error) {
		return stack.DialUDPAddrPort(netip.AddrPort{}, dst)
	}
	t.dev = wg.NewDevice(dev, conn.NewDefaultBind(), wg.NewLogger(wg.LogLevelSilent, ""))
	defer func() {
		if err != nil {
			t.stop()
		}
	}()
	if err := t.dev.IpcSet(c.Settings); err != nil {
		return nil, err
	}
	if err := t.dev.Up(); err != nil {
		return nil, err
	}
	if err := t.serve(); err != nil {
		return nil, err
	}
	t.greet()
	return t, nil
}

func (t *tunnel) stop() {
	t.close()
	t.dev.Close()
}

// update sets new server addresses after the phone changed its network.
func (t *tunnel) update(settings string) {
	t.dev.IpcSet(settings)
	t.dev.BindUpdate()
	t.greet()
}

// greet asks every server for an answer, because WireGuard is silent without traffic.
func (t *tunnel) greet() {
	state, _ := t.dev.IpcGet()
	for line := range strings.Lines(state) {
		key, ok := strings.CutPrefix(strings.TrimSpace(line), "public_key=")
		var pk wg.NoisePublicKey
		if !ok || pk.FromHex(key) != nil {
			continue
		}
		if peer := t.dev.LookupPeer(pk); peer != nil {
			go peer.SendHandshakeInitiation(false)
		}
	}
}

// answered returns the time of the last answer from any server in Unix seconds, or 0.
func (t *tunnel) answered() (last int64) {
	state, _ := t.dev.IpcGet()
	for line := range strings.Lines(state) {
		if v, ok := strings.CutPrefix(strings.TrimSpace(line), "last_handshake_time_sec="); ok {
			sec, _ := strconv.ParseInt(v, 10, 64)
			last = max(last, sec)
		}
	}
	return last
}

// newKeys returns a private key and its public key, 32 bytes each.
func newKeys() ([]byte, error) {
	key, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	return append(key.Bytes(), key.PublicKey().Bytes()...), nil
}
