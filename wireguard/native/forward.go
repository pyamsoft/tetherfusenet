package main

import (
	"context"
	"io"
	"net"
	"net/netip"
	"sync"
	"syscall"
	"time"

	"github.com/xjasonlyu/tun2socks/v2/core/adapter"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
)

const (
	maxConnections = 256
	dialTimeout    = 10 * time.Second
	udpIdleTimeout = 2 * time.Minute
)

type forwarder struct {
	ctx        context.Context
	cancel     context.CancelFunc
	mu         sync.Mutex
	active     int
	workers    sync.WaitGroup
	udpCtx     context.Context
	resetUDP   context.CancelFunc
	network    uint64
	route      uint64
	bindSocket func(uint64, uintptr) error
}

func newForwarder() *forwarder {
	ctx, cancel := context.WithCancel(context.Background())
	udpCtx, resetUDP := context.WithCancel(ctx)
	return &forwarder{ctx: ctx, cancel: cancel, udpCtx: udpCtx, resetUDP: resetUDP}
}

func (f *forwarder) setNetwork(preferred, current uint64) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.network == preferred && f.route == current {
		return
	}
	f.network, f.route = preferred, current
	f.resetUDP()
	f.udpCtx, f.resetUDP = context.WithCancel(f.ctx)
}

func (f *forwarder) close() {
	f.mu.Lock()
	f.cancel()
	f.mu.Unlock()
	f.workers.Wait()
}

func (f *forwarder) HandleTCP(client adapter.TCPConn) {
	f.start(client, client.ID(), "tcp", relayTCP)
}

func (f *forwarder) HandleUDP(client adapter.UDPConn) {
	f.start(client, client.ID(), "udp", relayUDP)
}

func (f *forwarder) start(client net.Conn, id stack.TransportEndpointID, protocol string, relay func(net.Conn, net.Conn)) {
	address, ok := netip.AddrFromSlice(id.LocalAddress.AsSlice())
	f.mu.Lock()
	if !ok || !address.IsGlobalUnicast() || f.ctx.Err() != nil || f.active >= maxConnections {
		f.mu.Unlock()
		client.Close()
		return
	}
	f.active++
	f.workers.Add(1)
	ctx := f.ctx
	if protocol == "udp" {
		ctx = f.udpCtx
	}
	network, bindSocket := f.network, f.bindSocket
	f.mu.Unlock()

	go func() {
		defer f.workers.Done()
		defer func() {
			f.mu.Lock()
			f.active--
			f.mu.Unlock()
		}()
		defer client.Close()
		destination := netip.AddrPortFrom(address, id.LocalPort)
		dialer := net.Dialer{Timeout: dialTimeout}
		if network != 0 && bindSocket != nil {
			dialer.Control = func(_, _ string, socket syscall.RawConn) error {
				var bindErr error
				err := socket.Control(func(fd uintptr) { bindErr = bindSocket(network, fd) })
				if err != nil {
					return err
				}
				return bindErr
			}
		}
		upstream, err := dialer.DialContext(ctx, protocol, destination.String())
		if err != nil {
			return
		}
		defer upstream.Close()
		stop := context.AfterFunc(ctx, func() {
			client.Close()
			upstream.Close()
		})
		defer stop()
		relay(client, upstream)
	}()
}

func relayTCP(client, upstream net.Conn) {
	var done sync.WaitGroup
	copyStream := func(dst, src net.Conn) {
		defer done.Done()
		if _, err := io.Copy(dst, src); err != nil {
			client.Close()
			upstream.Close()
			return
		}
		if half, ok := dst.(interface{ CloseWrite() error }); ok {
			half.CloseWrite()
		}
	}
	done.Add(2)
	go copyStream(client, upstream)
	go copyStream(upstream, client)
	done.Wait()
}

func relayUDP(client, upstream net.Conn) {
	resetDeadline := func() {
		deadline := time.Now().Add(udpIdleTimeout)
		client.SetReadDeadline(deadline)
		upstream.SetReadDeadline(deadline)
	}
	var done sync.WaitGroup
	copyDatagrams := func(dst, src net.Conn) {
		defer done.Done()
		defer client.Close()
		defer upstream.Close()
		buf := make([]byte, 65535)
		for {
			n, err := src.Read(buf)
			if err != nil {
				return
			}
			resetDeadline()
			if _, err = dst.Write(buf[:n]); err != nil {
				return
			}
		}
	}
	resetDeadline()
	done.Add(2)
	go copyDatagrams(client, upstream)
	go copyDatagrams(upstream, client)
	done.Wait()
}
