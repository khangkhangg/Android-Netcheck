package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"net/http/httptest"
	"net/netip"
	"runtime"
	"strings"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
	"golang.org/x/net/proxy"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

func waitFor(t *testing.T, n *node, ok func(status) bool) status {
	t.Helper()
	found := make(chan status, 1)
	go func() {
		for b := n.next(); b != nil; b = n.next() {
			var s status
			json.Unmarshal(b, &s)
			if ok(s) {
				found <- s
				return
			}
		}
	}()
	select {
	case s := <-found:
		return s
	case <-time.After(30 * time.Second):
		t.Fatal("the expected status did not come")
		panic("unreachable")
	}
}

func datagram(secret string, dst netip.AddrPort, data []byte) []byte {
	a := dst.Addr().AsSlice()
	b := append([]byte(secret), byte(len(a)))
	b = binary.BigEndian.AppendUint16(append(b, a...), dst.Port())
	return append(b, data...)
}

// A local control server and a second node stand in for a real Tailscale account.
func TestNode(t *testing.T) {
	netns.SetEnabled(false)
	control := &testcontrol.Server{
		DERPMap:        integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"),
		DNSConfig:      &tailcfg.DNSConfig{Proxied: true},
		MagicDNSDomain: "tail-test.ts.net",
		AllOnline:      true,
		Logf:           logger.Discard,
	}
	control.HTTPTestServer = httptest.NewServer(control)
	defer control.HTTPTestServer.Close()
	controlURL = control.HTTPTestServer.URL

	peer := &tsnet.Server{Dir: t.TempDir(), Hostname: "peer", ControlURL: controlURL, Logf: logger.Discard, UserLogf: logger.Discard}
	defer peer.Close()
	up, err := peer.Up(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	ip4, ip6 := up.TailscaleIPs[0], up.TailscaleIPs[1]
	echo, err := peer.Listen("tcp", ":7")
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			c, err := echo.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(c, c); c.Close() }()
		}
	}()
	packets, err := peer.ListenPacket("udp", netip.AddrPortFrom(ip4, 7).String())
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		b := make([]byte, 2000)
		for {
			size, from, err := packets.ReadFrom(b)
			if err != nil {
				return
			}
			packets.WriteTo(b[:size], from)
		}
	}()

	control.RequireAuth = true
	n, err := startNode(t.TempDir(), "phone")
	if err != nil {
		t.Fatal(err)
	}
	defer n.stop()
	dial := func(secret, addr string) (net.Conn, error) {
		d, err := proxy.SOCKS5("tcp", n.tcp.Addr().String(), &proxy.Auth{User: socksUser, Password: secret}, nil)
		if err != nil {
			t.Fatal(err)
		}
		return d.Dial("tcp", addr)
	}

	s := waitFor(t, n, func(s status) bool { return s.URL != "" })
	if s.State != "NeedsLogin" {
		t.Fatalf("state %q before sign-in", s.State)
	}
	if _, err := dial(n.secret, netip.AddrPortFrom(ip4, 7).String()); err == nil {
		t.Fatal("connected before sign-in")
	}
	if !control.CompleteAuth(s.URL) {
		t.Fatal("sign-in failed")
	}
	s = waitFor(t, n, func(s status) bool { return s.State == "Running" && len(s.Peers) == 1 })
	if s.Peers[0].Name != "peer" || s.Peers[0].IP != ip4.String() || s.Suffix != "tail-test.ts.net" {
		t.Fatalf("status %+v", s)
	}

	for _, ip := range []netip.Addr{ip4, ip6} {
		c, err := dial(n.secret, netip.AddrPortFrom(ip, 7).String())
		if err != nil {
			t.Fatal(err)
		}
		io.WriteString(c, "hello")
		b := make([]byte, 5)
		if _, err := io.ReadFull(c, b); err != nil || string(b) != "hello" {
			t.Fatalf("TCP answer %q, %v", b, err)
		}
		c.Close()
	}
	if _, err := dial("wrong", netip.AddrPortFrom(ip4, 7).String()); err == nil {
		t.Fatal("a wrong secret was accepted")
	}
	if _, err := dial(n.secret, strings.TrimPrefix(controlURL, "http://")); err == nil {
		t.Fatal("the proxy reached an address outside the tailnet")
	}

	u, err := net.Dial("udp", n.udp.LocalAddr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	ask := func(b []byte, wait time.Duration) []byte {
		u.Write(b)
		u.SetReadDeadline(time.Now().Add(wait))
		answer := make([]byte, 2000)
		size, _ := u.Read(answer)
		return answer[:size]
	}
	if got := ask(datagram(n.secret, netip.AddrPortFrom(ip4, 7), []byte("ping")), 10*time.Second); string(got) != "ping" {
		t.Fatalf("UDP answer %q", got)
	}
	if got := ask(datagram(strings.Repeat("x", len(n.secret)), netip.AddrPortFrom(ip4, 7), []byte("ping")), time.Second); len(got) > 0 {
		t.Fatal("a wrong UDP secret was accepted")
	}
	question := dnsmessage.Message{Header: dnsmessage.Header{ID: 1, RecursionDesired: true}, Questions: []dnsmessage.Question{{
		Name: dnsmessage.MustNewName("peer.tail-test.ts.net."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
	packed, _ := question.Pack()
	var answer dnsmessage.Message
	if err := answer.Unpack(ask(datagram(n.secret, netip.MustParseAddrPort("192.168.1.1:53"), packed), 10*time.Second)); err != nil || len(answer.Answers) != 1 {
		t.Fatalf("DNS answer %v, %v", answer, err)
	}
	if a := answer.Answers[0].Body.(*dnsmessage.AResource).A; netip.AddrFrom4(a) != ip4 {
		t.Fatalf("DNS address %v", a)
	}
	if err := n.logout(); err != nil {
		t.Fatal(err)
	}
}

func TestStopLeavesNothing(t *testing.T) {
	netns.SetEnabled(false)
	controlURL = "http://127.0.0.1:1"
	dir := t.TempDir()
	run := func() {
		n, err := startNode(dir, "phone")
		if err != nil {
			t.Fatal(err)
		}
		n.stop()
		for n.next() != nil {
		}
	}
	run()
	time.Sleep(time.Second)
	before := runtime.NumGoroutine()
	for range 10 {
		run()
	}
	for end := time.Now().Add(20 * time.Second); runtime.NumGoroutine() > before+3; time.Sleep(200 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("%d goroutines, %d before", runtime.NumGoroutine(), before)
		}
	}
}
