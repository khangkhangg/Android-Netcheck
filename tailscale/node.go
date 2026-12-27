// Package main is the Tailscale node inside Netcheck. It has no tun device: the C engine
// hands it TCP over SOCKS5 and UDP datagrams, both on 127.0.0.1 and both with a secret.
package main

import (
	"cmp"
	"context"
	"crypto/rand"
	"crypto/subtle"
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
	"tailscale.com/net/socks5"
	"tailscale.com/net/tsaddr"
	"tailscale.com/tsnet"
)

const socksUser = "netcheck"

// Set by test builds with -ldflags -X. Empty means Tailscale's own server.
var controlURL string

type node struct {
	srv     *tsnet.Server
	client  *local.Client
	tcp     net.Listener
	udp     *net.UDPConn
	secret  string
	running atomic.Bool
	changed chan struct{}
	ctx     context.Context
	cancel  context.CancelFunc
}

func startNode(dir, hostname string) (_ *node, err error) {
	// tsnet would send its log to log.tailscale.com, and it logs the sign-in address.
	envknob.SetNoLogsNoSupport()
	log.SetOutput(io.Discard)
	discard := func(string, ...any) {}

	n := &node{secret: rand.Text(), changed: make(chan struct{}, 1)}
	n.ctx, n.cancel = context.WithCancel(context.Background())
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
	if err := n.listen(); err != nil {
		return nil, err
	}
	proxy := &socks5.Server{Logf: discard, Dialer: n.dialTCP, Username: socksUser, Password: n.secret}
	go proxy.Serve(n.tcp)
	go n.relayUDP()
	go n.watch()
	return n, nil
}

// listen opens TCP and UDP on the same free loopback port.
func (n *node) listen() (err error) {
	for range 20 {
		if n.tcp, err = net.Listen("tcp4", "127.0.0.1:0"); err != nil {
			return err
		}
		addr := n.tcp.Addr().(*net.TCPAddr)
		if n.udp, err = net.ListenUDP("udp4", &net.UDPAddr{IP: addr.IP, Port: addr.Port}); err == nil {
			return nil
		}
		n.tcp.Close()
	}
	return err
}

func (n *node) port() int { return n.tcp.Addr().(*net.TCPAddr).Port }

func (n *node) stop() {
	n.cancel()
	if n.tcp != nil {
		n.tcp.Close()
	}
	if n.udp != nil {
		n.udp.Close()
	}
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

func (n *node) dialTCP(ctx context.Context, network, addr string) (net.Conn, error) {
	dst, err := netip.ParseAddrPort(addr)
	if err != nil {
		return nil, err
	}
	if network != "tcp" {
		return nil, errors.ErrUnsupported
	}
	if err := n.check(dst); err != nil {
		return nil, err
	}
	return n.srv.Sys().Dialer.Get().NetstackDialTCP(ctx, dst)
}

const (
	udpIdle    = 5 * time.Minute // the C engine's UDP_TIMEOUT_ANY
	maxFlows   = 1024
	maxPayload = 65535
)

type flow struct{ client, dst netip.AddrPort }

// relayUDP reads datagrams of secret, address length (4 or 16), address, port and data.
// Answers go back without a header, because the engine has one socket for each flow.
func (n *node) relayUDP() {
	flows := make(chan flow, maxFlows)
	open := map[flow]net.Conn{}
	defer func() {
		for _, c := range open {
			c.Close()
		}
	}()
	buf := make([]byte, maxPayload)
	for {
		size, client, err := n.udp.ReadFromUDPAddrPort(buf)
		if n.ctx.Err() != nil {
			return
		}
		if err != nil {
			continue
		}
		for len(flows) > 0 {
			f := <-flows
			open[f].Close()
			delete(open, f)
		}
		dst, data, ok := n.parse(buf[:size])
		if !ok {
			continue
		}
		// A name lookup keeps the address of the phone's own DNS server.
		if dst.Port() == 53 && !tsaddr.IsTailscaleIP(dst.Addr()) {
			go n.lookup(slices.Clone(data), client)
			continue
		}
		f := flow{client, dst}
		c := open[f]
		if c == nil {
			if n.check(dst) != nil || len(open) >= maxFlows {
				continue
			}
			if c, err = n.srv.Sys().Dialer.Get().NetstackDialUDP(n.ctx, dst); err != nil {
				continue
			}
			open[f] = c
			go func() {
				n.answer(c, client)
				flows <- f
			}()
		}
		c.SetReadDeadline(time.Now().Add(udpIdle))
		c.Write(data)
	}
}

func (n *node) parse(b []byte) (dst netip.AddrPort, data []byte, ok bool) {
	s := len(n.secret)
	if len(b) < s+1 || subtle.ConstantTimeCompare(b[:s], []byte(n.secret)) != 1 {
		return
	}
	size := int(b[s])
	b = b[s+1:]
	if len(b) < size+2 {
		return
	}
	addr, ok := netip.AddrFromSlice(b[:size])
	port := uint16(b[size])<<8 | uint16(b[size+1])
	return netip.AddrPortFrom(addr, port), b[size+2:], ok
}

func (n *node) answer(c net.Conn, client netip.AddrPort) {
	buf := make([]byte, maxPayload)
	for {
		size, err := c.Read(buf)
		if err != nil {
			return
		}
		c.SetReadDeadline(time.Now().Add(udpIdle))
		n.udp.WriteToUDPAddrPort(buf[:size], client)
	}
}

func (n *node) lookup(question []byte, client netip.AddrPort) {
	ctx, cancel := context.WithTimeout(n.ctx, 5*time.Second)
	defer cancel()
	if out, err := n.srv.Sys().DNSManager.Get().Query(ctx, question, "udp", client); err == nil {
		n.udp.WriteToUDPAddrPort(out, client)
	}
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
