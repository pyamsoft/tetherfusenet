package main

import (
	"context"
	"io"
	"os"
	"sync"
	"sync/atomic"
	"time"

	"golang.zx2c4.com/wireguard/tun"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
)

// packetDevice joins WireGuard to the userspace IP stack without an OS TUN.
type packetDevice struct {
	link             *channel.Endpoint
	ctx              context.Context
	cancel           context.CancelFunc
	events           chan tun.Event
	closeOnce        sync.Once
	latestPacketTime atomic.Int64
}

func newPacketDevice() *packetDevice {
	ctx, cancel := context.WithCancel(context.Background())
	return &packetDevice{link: channel.New(256, mtu, ""), ctx: ctx, cancel: cancel, events: make(chan tun.Event)}
}

func (d *packetDevice) File() *os.File           { return nil }
func (d *packetDevice) MTU() (int, error)        { return mtu, nil }
func (d *packetDevice) Name() (string, error)    { return "tetherfusenet", nil }
func (d *packetDevice) Events() <-chan tun.Event { return d.events }
func (d *packetDevice) BatchSize() int           { return 1 }

func (d *packetDevice) Close() error {
	d.closeOnce.Do(func() {
		close(d.events)
		d.cancel()
		d.link.Close()
	})
	return nil
}

func (d *packetDevice) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	packet := d.link.ReadContext(d.ctx)
	if packet == nil {
		return 0, os.ErrClosed
	}
	defer packet.DecRef()
	view := packet.ToView()
	defer view.Release()
	if view.Size() > len(bufs[0])-offset {
		return 0, io.ErrShortBuffer
	}
	sizes[0] = copy(bufs[0][offset:], view.AsSlice())
	return 1, nil
}

func (d *packetDevice) Write(bufs [][]byte, offset int) (int, error) {
	for _, buf := range bufs {
		data := buf[offset:]
		var protocol tcpip.NetworkProtocolNumber
		switch header.IPVersion(data) {
		case header.IPv4Version:
			protocol = header.IPv4ProtocolNumber
		case header.IPv6Version:
			protocol = header.IPv6ProtocolNumber
		default:
			continue
		}
		d.latestPacketTime.Store(time.Now().UnixMilli())
		packet := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(data)})
		d.link.InjectInbound(protocol, packet)
		packet.DecRef()
	}
	return len(bufs), nil
}
