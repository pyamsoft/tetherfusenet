package main

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"net/netip"
	"strings"

	"github.com/xjasonlyu/tun2socks/v2/core"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
)

const mtu = 1280

type gateway struct {
	device        *device.Device
	virtual       *packetDevice
	stack         *stack.Stack
	forward       *forwarder
	companionPeer string
}

type gatewayConfig struct {
	host        netip.Addr
	port        uint16
	privateKey  string
	peerKey     string
	clientAddrs []netip.Addr
	preferred   uint64
	current     uint64
	bindSocket  func(uint64, uintptr) error
}

func keyPair() (string, string, error) {
	key, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return "", "", err
	}
	return base64.StdEncoding.EncodeToString(key.Bytes()),
		base64.StdEncoding.EncodeToString(key.PublicKey().Bytes()), nil
}

func ipcKey(encoded string) (string, error) {
	key, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil || len(key) != 32 {
		return "", fmt.Errorf("invalid WireGuard key")
	}
	return hex.EncodeToString(key), nil
}

func startGateway(options gatewayConfig) (*gateway, uint16, error) {
	privateHex, err := ipcKey(options.privateKey)
	if err != nil {
		return nil, 0, err
	}
	peerHex, err := ipcKey(options.peerKey)
	if err != nil {
		return nil, 0, err
	}

	virtual := newPacketDevice()
	relay := newForwarder()
	relay.bindSocket = options.bindSocket
	relay.setNetwork(options.preferred, options.current)
	packetStack, err := core.CreateStack(&core.Config{LinkEndpoint: virtual.link, TransportHandler: relay})
	if err != nil {
		relay.close()
		virtual.Close()
		return nil, 0, err
	}

	bind := &localBind{host: options.host}
	wg := device.NewDevice(virtual, bind, device.NewLogger(device.LogLevelSilent, ""))
	result := &gateway{device: wg, virtual: virtual, stack: packetStack, forward: relay}
	var config strings.Builder
	fmt.Fprintf(&config, "private_key=%s\nlisten_port=%d\nreplace_peers=true\npublic_key=%s\n", privateHex, options.port, peerHex)
	for _, addr := range options.clientAddrs {
		fmt.Fprintf(&config, "allowed_ip=%s\n", netip.PrefixFrom(addr, addr.BitLen()))
	}
	if err := wg.IpcSet(config.String()); err != nil {
		result.close()
		return nil, 0, fmt.Errorf("configure WireGuard: %w", err)
	}
	if err := wg.Up(); err != nil {
		result.close()
		return nil, 0, fmt.Errorf("listen for WireGuard: %w", err)
	}
	return result, bind.port(), nil
}

func (g *gateway) close() {
	g.device.Close()
	g.forward.close()
	g.stack.Close()
	g.stack.Wait()
}

func (g *gateway) setCompanionPeer(publicKey string, addrs []netip.Addr) error {
	if g.companionPeer == publicKey {
		return nil
	}
	var config strings.Builder
	if g.companionPeer != "" {
		fmt.Fprintf(&config, "public_key=%s\nremove=true\n", g.companionPeer)
	}
	if publicKey != "" {
		fmt.Fprintf(&config, "public_key=%s\nreplace_allowed_ips=true\n", publicKey)
		for _, addr := range addrs {
			fmt.Fprintf(&config, "allowed_ip=%s\n", netip.PrefixFrom(addr, addr.BitLen()))
		}
	}
	if err := g.device.IpcSet(config.String()); err != nil {
		return err
	}
	g.companionPeer = publicKey
	return nil
}

var _ tun.Device = (*packetDevice)(nil)

func main() {}
