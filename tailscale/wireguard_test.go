package main

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	awgconn "github.com/amnezia-vpn/amneziawg-go/v3/conn"
	awgdevice "github.com/amnezia-vpn/amneziawg-go/v3/device"
	awgstack "github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/net/proxy"
	"golang.zx2c4.com/wireguard/conn"
	wg "golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

type server interface {
	IpcSet(string) error
	IpcGet() (string, error)
	Up() error
	Close()
}

// The plain server is the original WireGuard, so this also checks that both understand each other.
func TestTunnel(t *testing.T) {
	inside := netip.MustParseAddr("10.1.0.1")
	t.Run("plain", func(t *testing.T) {
		tun, stack, err := netstack.CreateNetTUN([]netip.Addr{inside}, nil, 1420)
		if err != nil {
			t.Fatal(err)
		}
		echo(t, stack.ListenTCPAddrPort, stack.ListenUDPAddrPort, inside)
		checkTunnel(t, wg.NewDevice(tun, conn.NewDefaultBind(), wg.NewLogger(0, "")), inside, "")
	})
	t.Run("obfuscated", func(t *testing.T) {
		tun, stack, err := awgstack.CreateNetTUN([]netip.Addr{inside}, nil, 1420)
		if err != nil {
			t.Fatal(err)
		}
		echo(t, stack.ListenTCPAddrPort, stack.ListenUDPAddrPort, inside)
		checkTunnel(t, awgdevice.NewDevice(tun, awgconn.NewDefaultBind(), awgdevice.NewLogger(0, "")), inside,
			"jc=11\njmin=472\njmax=1277\ns1=122\ns2=134\ns3=13\ns4=13\n"+
				"h1=1318795025-1318795156\nh2=1029272944-1029273095\nh3=966737016-966737098\nh4=282229905-429495047\n")
	})
}

func echo[L net.Listener, U net.PacketConn](
	t *testing.T, tcp func(netip.AddrPort) (L, error), udp func(netip.AddrPort) (U, error), ip netip.Addr,
) {
	l, err := tcp(netip.AddrPortFrom(ip, 7))
	if err != nil {
		t.Fatal(err)
	}
	u, err := udp(netip.AddrPortFrom(ip, 7))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for c, err := l.Accept(); err == nil; c, err = l.Accept() {
			go func() { io.Copy(c, c); c.Close() }()
		}
	}()
	go func() {
		b := make([]byte, 2000)
		for n, from, err := u.ReadFrom(b); err == nil; n, from, err = u.ReadFrom(b) {
			u.WriteTo(b[:n], from)
		}
	}()
}

func checkTunnel(t *testing.T, s server, inside netip.Addr, extra string) {
	defer s.Close()
	key := func() (string, string) {
		k, err := ecdh.X25519().GenerateKey(rand.Reader)
		if err != nil {
			t.Fatal(err)
		}
		return hex.EncodeToString(k.Bytes()), hex.EncodeToString(k.PublicKey().Bytes())
	}
	serverKey, serverPub := key()
	phoneKey, phonePub := key()
	socket, err := net.ListenPacket("udp", ":0")
	if err != nil {
		t.Fatal(err)
	}
	port := socket.LocalAddr().(*net.UDPAddr).Port
	socket.Close()
	if err := s.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\n%spublic_key=%s\nallowed_ip=10.1.0.2/32\n",
		serverKey, port, extra, phonePub)); err != nil {
		t.Fatal(err)
	}
	if err := s.Up(); err != nil {
		t.Fatal(err)
	}
	config, _ := json.Marshal(tunnelConfig{
		Addresses: []netip.Addr{netip.MustParseAddr("10.1.0.2")}, MTU: 1420,
		Settings: fmt.Sprintf("private_key=%s\n%spublic_key=%s\nendpoint=127.0.0.1:%d\nallowed_ip=0.0.0.0/0\n",
			phoneKey, extra, serverPub, port),
	})
	phone, err := startTunnel(config)
	if err != nil {
		t.Fatal(err)
	}
	defer phone.stop()
	for end := time.Now().Add(10 * time.Second); phone.answered() == 0; time.Sleep(50 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the server did not answer")
		}
	}
	checkRelay(t, &phone.relay, inside)
}

func checkRelay(t *testing.T, phone *relay, inside netip.Addr) {
	d, _ := proxy.SOCKS5("tcp", phone.tcp.Addr().String(), &proxy.Auth{User: socksUser, Password: phone.secret}, nil)
	c, err := d.Dial("tcp", netip.AddrPortFrom(inside, 7).String())
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	io.WriteString(c, "hello")
	b := make([]byte, 5)
	if _, err := io.ReadFull(c, b); err != nil || string(b) != "hello" {
		t.Fatalf("TCP answer %q, %v", b, err)
	}
	u, err := net.Dial("udp", phone.udp.LocalAddr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	u.Write(datagram(phone.secret, netip.AddrPortFrom(inside, 7), []byte("ping")))
	u.SetReadDeadline(time.Now().Add(5 * time.Second))
	if n, err := u.Read(b); err != nil || string(b[:n]) != "ping" {
		t.Fatalf("UDP answer %q, %v", b[:n], err)
	}
}

func TestNewKeys(t *testing.T) {
	b, err := newKeys()
	if err != nil || len(b) != 64 {
		t.Fatal(len(b), err)
	}
	key, err := ecdh.X25519().NewPrivateKey(b[:32])
	if err != nil || string(key.PublicKey().Bytes()) != string(b[32:]) {
		t.Fatal("the public key does not belong to the private key", err)
	}
}

func TestPipe(t *testing.T) {
	inside := netip.MustParseAddr("10.8.0.1")
	dev, stack, err := awgstack.CreateNetTUN([]netip.Addr{inside}, nil, 1500)
	if err != nil {
		t.Fatal(err)
	}
	defer dev.Close()
	echo(t, stack.ListenTCPAddrPort, stack.ListenUDPAddrPort, inside)
	ours, theirs := net.Pipe()
	server := &pipe{packets: theirs, dev: dev}
	go server.receive()
	go server.send(1500)
	config, _ := json.Marshal(tunnelConfig{Addresses: []netip.Addr{netip.MustParseAddr("10.8.0.2")}, MTU: 1500})
	phone, err := startPipe(ours, config)
	if err != nil {
		t.Fatal(err)
	}
	defer phone.stop()
	checkRelay(t, &phone.relay, inside)
}

func TestPipeStopsAfterTheVPNEnded(t *testing.T) {
	ours, theirs := net.Pipe()
	config, _ := json.Marshal(tunnelConfig{Addresses: []netip.Addr{netip.MustParseAddr("10.8.0.2")}, MTU: 1500})
	phone, err := startPipe(ours, config)
	if err != nil {
		t.Fatal(err)
	}
	theirs.Close()
	for range 3 {
		u, _ := phone.dialUDP(netip.MustParseAddrPort("10.8.0.1:7"))
		go u.Write([]byte("ping"))
	}
	time.Sleep(200 * time.Millisecond)
	done := make(chan bool)
	go func() { phone.stop(); close(done) }()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("stop waits forever")
	}
}
