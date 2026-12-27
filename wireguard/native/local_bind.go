package main

import (
	"net"
	"net/netip"
	"sync"

	"golang.zx2c4.com/wireguard/conn"
)

// localBind exposes the server only on the address assigned to the hotspot.
type localBind struct {
	host       netip.Addr
	mu         sync.RWMutex
	conn       *net.UDPConn
	openSocket func(port uint16) (*net.UDPConn, error)
}

func (b *localBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.conn != nil {
		return nil, 0, conn.ErrBindAlreadyOpen
	}
	var socket *net.UDPConn
	var err error
	if b.openSocket == nil {
		socket, err = net.ListenUDP("udp4", net.UDPAddrFromAddrPort(netip.AddrPortFrom(b.host, port)))
	} else {
		socket, err = b.openSocket(port)
	}
	if err != nil {
		return nil, 0, err
	}
	b.conn = socket
	receive := func(packets [][]byte, sizes []int, endpoints []conn.Endpoint) (int, error) {
		n, remote, err := socket.ReadFromUDPAddrPort(packets[0])
		if err != nil {
			return 0, err
		}
		sizes[0] = n
		endpoints[0] = &conn.StdNetEndpoint{AddrPort: netip.AddrPortFrom(remote.Addr().Unmap(), remote.Port())}
		return 1, nil
	}
	return []conn.ReceiveFunc{receive}, uint16(socket.LocalAddr().(*net.UDPAddr).Port), nil
}

func (b *localBind) port() uint16 {
	b.mu.RLock()
	defer b.mu.RUnlock()
	return uint16(b.conn.LocalAddr().(*net.UDPAddr).Port)
}

func (b *localBind) Close() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.conn == nil {
		return nil
	}
	err := b.conn.Close()
	b.conn = nil
	return err
}

func (b *localBind) SetMark(uint32) error { return nil }
func (b *localBind) BatchSize() int       { return 1 }

func (b *localBind) ParseEndpoint(value string) (conn.Endpoint, error) {
	address, err := netip.ParseAddrPort(value)
	if err != nil {
		return nil, err
	}
	return &conn.StdNetEndpoint{AddrPort: address}, nil
}

func (b *localBind) Send(packets [][]byte, endpoint conn.Endpoint) error {
	remote, ok := endpoint.(*conn.StdNetEndpoint)
	if !ok {
		return conn.ErrWrongEndpointType
	}
	b.mu.RLock()
	socket := b.conn
	b.mu.RUnlock()
	if socket == nil {
		return net.ErrClosed
	}
	for _, packet := range packets {
		if _, err := socket.WriteToUDPAddrPort(packet, remote.AddrPort); err != nil {
			return err
		}
	}
	return nil
}
