// Package main is the Tailscale node and the WireGuard client inside Netcheck.
// They have no tun device: the C engine hands them the traffic through a relay.
package main

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/netip"
	"slices"
	"strings"
	"sync/atomic"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/ipn"
	"tailscale.com/net/tsaddr"
	"tailscale.com/tsnet"
)

// Set by test builds with -ldflags -X. Empty means Tailscale's own server.
var controlURL string

type node struct {
	relay
	srv     *tsnet.Server
	client  *local.Client
	running atomic.Bool
	changed chan struct{}
}

func startNode(dir, hostname string) (_ *node, err error) {
	// tsnet would send its log to log.tailscale.com, and it logs the sign-in address.
	envknob.SetNoLogsNoSupport()
	log.SetOutput(io.Discard)
	discard := func(string, ...any) {}

	n := &node{relay: newRelay(), changed: make(chan struct{}, 1)}
	n.dialTCP, n.dialUDP, n.lookup = n.tcpTo, n.udpTo, n.answerName
	n.srv = &tsnet.Server{Dir: dir, Hostname: hostname, ControlURL: controlURL, Logf: discard, UserLogf: discard}
	defer func() {
		if err != nil {
			n.stop()
		}
	}()
	if err := n.srv.Start(); err != nil {
		return nil, err
	}
	if n.client, err = n.srv.LocalClient(); err != nil {
		return nil, err
	}
	// No subnet routes from the network, and no connections into the phone.
	if _, err := n.client.EditPrefs(n.ctx, &ipn.MaskedPrefs{
		Prefs:       ipn.Prefs{RouteAll: false, ShieldsUp: true},
		RouteAllSet: true, ShieldsUpSet: true,
	}); err != nil {
		return nil, err
	}
	if err := n.serve(); err != nil {
		return nil, err
	}
	go n.watch()
	return n, nil
}

func (n *node) stop() {
	n.close()
	n.srv.Close()
}

// check keeps the proxy from being a way out to anything but the tailnet.
func (n *node) check(dst netip.AddrPort) error {
	if !tsaddr.IsTailscaleIP(dst.Addr()) {
		return errors.New("not a Tailscale address")
	}
	if !n.running.Load() {
		return errors.New("Tailscale is not connected")
	}
	return nil
}

func (n *node) tcpTo(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
	if err := n.check(dst); err != nil {
		return nil, err
	}
	return n.srv.Sys().Dialer.Get().NetstackDialTCP(ctx, dst)
}

func (n *node) udpTo(dst netip.AddrPort) (net.Conn, error) {
	if err := n.check(dst); err != nil {
		return nil, err
	}
	return n.srv.Sys().Dialer.Get().NetstackDialUDP(n.ctx, dst)
}

// answerName takes the name lookups, which keep the address of the phone's own DNS server.
func (n *node) answerName(dst netip.AddrPort, data []byte, client netip.AddrPort) bool {
	if dst.Port() != 53 || tsaddr.IsTailscaleIP(dst.Addr()) {
		return false
	}
	question := slices.Clone(data)
	go func() {
		ctx, cancel := context.WithTimeout(n.ctx, 5*time.Second)
		defer cancel()
		if out, err := n.srv.Sys().DNSManager.Get().Query(ctx, question, "udp", client); err == nil {
			n.udp.WriteToUDPAddrPort(out, client)
		}
	}()
	return true
}

func (n *node) watch() {
	defer close(n.changed)
	for n.ctx.Err() == nil {
		w, err := n.client.WatchIPNBus(n.ctx, ipn.NotifyInitialState|ipn.NotifyPeerChanges)
		if err != nil {
			time.Sleep(time.Second)
			continue
		}
		for {
			m, err := w.Next()
			if err != nil {
				break
			}
			if m.State != nil {
				n.running.Store(*m.State == ipn.Running)
			}
			select {
			case n.changed <- struct{}{}:
			default:
			}
		}
		w.Close()
	}
}

type device struct {
	Name   string `json:"name"`
	IP     string `json:"ip"`
	Online bool   `json:"online"`
}

type status struct {
	State  string   `json:"state"`
	URL    string   `json:"url"`
	Suffix string   `json:"suffix"`
	Self   device   `json:"self"`
	Peers  []device `json:"peers"`
}

// next waits for a change and returns the status as JSON, or nil after stop.
func (n *node) next() []byte {
	if _, ok := <-n.changed; !ok {
		return nil
	}
	st, err := n.client.Status(n.ctx)
	if err != nil {
		return []byte("{}")
	}
	s := status{State: st.BackendState, URL: st.AuthURL, Peers: []device{}}
	if st.CurrentTailnet != nil && st.CurrentTailnet.MagicDNSEnabled {
		s.Suffix = strings.ToLower(st.CurrentTailnet.MagicDNSSuffix)
	}
	if st.Self != nil {
		s.Self = device{shortName(st.Self.DNSName, st.Self.HostName), firstIP(st.Self.TailscaleIPs), st.Self.Online}
	}
	for _, p := range st.Peer {
		// Some networks carry hundreds of rented exit nodes, which are not devices.
		if p.ShareeNode || p.ExitNodeOption && p.Location != nil {
			continue
		}
		s.Peers = append(s.Peers, device{shortName(p.DNSName, p.HostName), firstIP(p.TailscaleIPs), p.Online})
	}
	slices.SortFunc(s.Peers, func(a, b device) int { return cmp.Compare(a.Name, b.Name) })
	out, _ := json.Marshal(s)
	return out
}

func shortName(dns, host string) string {
	name, _, _ := strings.Cut(dns, ".")
	return cmp.Or(name, host)
}

func firstIP(ips []netip.Addr) string {
	if len(ips) == 0 {
		return ""
	}
	return ips[0].String()
}

func (n *node) login() error { return n.client.StartLoginInteractive(n.ctx) }

func (n *node) logout() error {
	ctx, cancel := context.WithTimeout(n.ctx, 10*time.Second)
	defer cancel()
	return n.client.Logout(ctx)
}
