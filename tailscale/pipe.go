package main

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/netip"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// pipe relays traffic to a VPN that another library runs. Each read or write on packets is one IP packet.
type pipe struct {
	relay
	packets io.ReadWriteCloser
	dev     tun.Device
}

func startPipe(packets io.ReadWriteCloser, config []byte) (*pipe, error) {
	var c tunnelConfig
	err := json.Unmarshal(config, &c)
	var stack *netstack.Net
	p := &pipe{relay: newRelay(), packets: packets}
	if err == nil {
		p.dev, stack, err = netstack.CreateNetTUN(c.Addresses, nil, c.MTU)
	}
	if err != nil {
		packets.Close()
		return nil, err
	}
	p.dialTCP = func(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
		return stack.DialContextTCPAddrPort(ctx, dst)
	}
	p.dialUDP = func(dst netip.AddrPort) (net.Conn, error) {
		return stack.DialUDPAddrPort(netip.AddrPort{}, dst)
	}
	if err := p.serve(); err != nil {
		p.stop()
		return nil, err
	}
	go p.receive()
	go p.send(c.MTU)
	return p, nil
}

func (p *pipe) receive() {
	b := make([]byte, 65536)
	for {
		n, err := p.packets.Read(b)
		if err != nil {
			return
		}
		p.dev.Write([][]byte{b[:n]}, 0)
	}
}

func (p *pipe) send(mtu int) {
	b, sizes := make([]byte, mtu+64), []int{0}
	for {
		if _, err := p.dev.Read([][]byte{b}, sizes, 0); err != nil {
			return
		}
		// Goes on after an error, because dev.Close waits until its packets are read.
		p.packets.Write(b[:sizes[0]])
	}
}

func (p *pipe) stop() {
	p.close()
	p.packets.Close()
	p.dev.Close()
}
