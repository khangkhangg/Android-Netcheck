package main

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"errors"
	"net"
	"net/netip"
	"time"

	"tailscale.com/net/socks5"
)

const socksUser = "netcheck"

// relay takes the traffic of the C engine on 127.0.0.1, TCP over SOCKS5 and
// UDP as datagrams, both with a secret that keeps other apps out.
type relay struct {
	tcp     net.Listener
	udp     *net.UDPConn
	secret  string
	ctx     context.Context
	cancel  context.CancelFunc
	dialTCP func(ctx context.Context, dst netip.AddrPort) (net.Conn, error)
	dialUDP func(dst netip.AddrPort) (net.Conn, error)
	// lookup may answer a datagram itself. It must copy the data that it keeps.
	lookup func(dst netip.AddrPort, data []byte, client netip.AddrPort) bool
}

func newRelay() relay {
	ctx, cancel := context.WithCancel(context.Background())
	return relay{secret: rand.Text(), ctx: ctx, cancel: cancel}
}

func (r *relay) serve() error {
	if err := r.listen(); err != nil {
		return err
	}
	proxy := &socks5.Server{Logf: func(string, ...any) {}, Dialer: r.dial, Username: socksUser, Password: r.secret}
	go proxy.Serve(r.tcp)
	go r.relayUDP()
	return nil
}

func (r *relay) dial(ctx context.Context, network, addr string) (net.Conn, error) {
	dst, err := netip.ParseAddrPort(addr)
	if err != nil {
		return nil, err
	}
	if network != "tcp" {
		return nil, errors.ErrUnsupported
	}
	return r.dialTCP(ctx, dst)
}

func (r *relay) close() {
	r.cancel()
	if r.tcp != nil {
		r.tcp.Close()
	}
	if r.udp != nil {
		r.udp.Close()
	}
}

func idle(dst netip.AddrPort) time.Duration {
	if dst.Port() == 53 {
		return dnsIdle
	}
	return udpIdle
}

// listen opens TCP and UDP on the same free loopback port.
func (r *relay) listen() (err error) {
	for range 20 {
		if r.tcp, err = net.Listen("tcp4", "127.0.0.1:0"); err != nil {
			return err
		}
		addr := r.tcp.Addr().(*net.TCPAddr)
		if r.udp, err = net.ListenUDP("udp4", &net.UDPAddr{IP: addr.IP, Port: addr.Port}); err == nil {
			return nil
		}
		r.tcp.Close()
	}
	return err
}

func (r *relay) port() int { return r.tcp.Addr().(*net.TCPAddr).Port }

const (
	udpIdle    = 5 * time.Minute  // the C engine's UDP_TIMEOUT_ANY
	dnsIdle    = 15 * time.Second // and its UDP_TIMEOUT_53
	maxFlows   = 1024
	maxPayload = 65535
)

type flow struct{ client, dst netip.AddrPort }

// relayUDP reads datagrams of secret, address length (4 or 16), address, port and data.
// Answers go back without a header, because the engine has one socket for each flow.
func (r *relay) relayUDP() {
	flows := make(chan flow, maxFlows)
	open := map[flow]net.Conn{}
	defer func() {
		for _, c := range open {
			c.Close()
		}
	}()
	buf := make([]byte, maxPayload)
	for {
		size, client, err := r.udp.ReadFromUDPAddrPort(buf)
		if r.ctx.Err() != nil {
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
		dst, data, ok := r.parse(buf[:size])
		if !ok {
			continue
		}
		if r.lookup != nil && r.lookup(dst, data, client) {
			continue
		}
		f := flow{client, dst}
		c := open[f]
		if c == nil {
			if len(open) >= maxFlows {
				continue
			}
			if c, err = r.dialUDP(dst); err != nil {
				continue
			}
			open[f] = c
			go func() {
				r.answer(c, client, idle(dst))
				flows <- f
			}()
		}
		c.SetReadDeadline(time.Now().Add(idle(dst)))
		c.Write(data)
	}
}

func (r *relay) parse(b []byte) (dst netip.AddrPort, data []byte, ok bool) {
	s := len(r.secret)
	if len(b) < s+1 || subtle.ConstantTimeCompare(b[:s], []byte(r.secret)) != 1 {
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

func (r *relay) answer(c net.Conn, client netip.AddrPort, wait time.Duration) {
	buf := make([]byte, maxPayload)
	for {
		size, err := c.Read(buf)
		if err != nil {
			return
		}
		c.SetReadDeadline(time.Now().Add(wait))
		r.udp.WriteToUDPAddrPort(buf[:size], client)
	}
}
