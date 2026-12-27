package main

/*
#include <jni.h>
#include <stdlib.h>
#include <android/multinetwork.h>
#cgo LDFLAGS: -landroid

static inline const char *get_utf(JNIEnv *env, jstring value) {
	return (*env)->GetStringUTFChars(env, value, NULL);
}

static inline void release_utf(JNIEnv *env, jstring value, const char *chars) {
	(*env)->ReleaseStringUTFChars(env, value, chars);
}

static inline jstring new_utf(JNIEnv *env, const char *value) {
	return (*env)->NewStringUTF(env, value);
}
*/
import "C"

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"unsafe"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
)

var (
	gatewayLock    sync.Mutex
	runningGateway *gateway
	clientLock     sync.Mutex
	runningClient  *device.Device
)

func readString(env *C.JNIEnv, value C.jstring) string {
	chars := C.get_utf(env, value)
	if chars == nil {
		return ""
	}
	defer C.release_utf(env, value, chars)
	return C.GoString(chars)
}

func writeString(env *C.JNIEnv, value string) C.jstring {
	chars := C.CString(value)
	defer C.free(unsafe.Pointer(chars))
	return C.new_utf(env, chars)
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_generateKeyPair
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_generateKeyPair(env *C.JNIEnv, _ C.jobject) C.jstring {
	privateKey, publicKey, err := keyPair()
	if err != nil {
		return 0
	}
	return writeString(env, privateKey+"\n"+publicKey)
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_start
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_start(env *C.JNIEnv, _ C.jobject, host, privateKey, peerKey, clientIPv4, clientIPv6 C.jstring, port C.jint, preferred, current C.jlong) C.jstring {
	gatewayLock.Lock()
	defer gatewayLock.Unlock()
	if runningGateway != nil {
		return writeString(env, "WireGuard is already running")
	}
	address, err := netip.ParseAddr(readString(env, host))
	if err != nil || !address.Is4() || address.IsUnspecified() || port < 1 || port > 65535 {
		return writeString(env, "The hotspot has no usable IPv4 address")
	}
	ipv4, err4 := netip.ParseAddr(readString(env, clientIPv4))
	ipv6, err6 := netip.ParseAddr(readString(env, clientIPv6))
	if err4 != nil || err6 != nil || !ipv4.Is4() || !ipv6.Is6() {
		return writeString(env, "Invalid WireGuard client addresses")
	}
	server, _, err := startGateway(gatewayConfig{
		host: address, port: uint16(port), privateKey: readString(env, privateKey),
		peerKey: readString(env, peerKey), clientAddrs: []netip.Addr{ipv4, ipv6},
		preferred: uint64(preferred), current: uint64(current), bindSocket: bindNetwork,
	})
	if err != nil {
		return writeString(env, err.Error())
	}
	runningGateway = server
	return 0
}

func bindNetwork(network uint64, fd uintptr) error {
	if result, errno := C.android_setsocknetwork(C.net_handle_t(network), C.int(fd)); result != 0 {
		if errno != nil {
			return errno
		}
		return syscall.ENETUNREACH
	}
	return nil
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_updateNetwork
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_updateNetwork(env *C.JNIEnv, receiver C.jobject, preferred, current C.jlong) {
	gatewayLock.Lock()
	defer gatewayLock.Unlock()
	if runningGateway != nil {
		runningGateway.forward.setNetwork(uint64(preferred), uint64(current))
	}
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_latestPacketTime
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_latestPacketTime(env *C.JNIEnv, receiver C.jobject) C.jlong {
	gatewayLock.Lock()
	defer gatewayLock.Unlock()
	if runningGateway == nil {
		return 0
	}
	return C.jlong(runningGateway.virtual.latestPacketTime.Load())
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_stop
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_stop(env *C.JNIEnv, receiver C.jobject) {
	gatewayLock.Lock()
	defer gatewayLock.Unlock()
	if runningGateway != nil {
		runningGateway.close()
		runningGateway = nil
	}
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_setCompanionPeer
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_setCompanionPeer(env *C.JNIEnv, receiver C.jobject, key, ipv4, ipv6 C.jstring) C.jstring {
	gatewayLock.Lock()
	defer gatewayLock.Unlock()
	if runningGateway == nil {
		return writeString(env, "WireGuard is not running")
	}
	publicKey := readString(env, key)
	if publicKey != "" {
		var err error
		publicKey, err = ipcKey(publicKey)
		if err != nil {
			return writeString(env, err.Error())
		}
	}
	v4, err4 := netip.ParseAddr(readString(env, ipv4))
	v6, err6 := netip.ParseAddr(readString(env, ipv6))
	if err4 != nil || err6 != nil || !v4.Is4() || !v6.Is6() {
		return writeString(env, "Invalid companion addresses")
	}
	if err := runningGateway.setCompanionPeer(publicKey, []netip.Addr{v4, v6}); err != nil {
		return writeString(env, err.Error())
	}
	return 0
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_startClient
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_startClient(env *C.JNIEnv, receiver C.jobject, tunFD, socketFD C.jint, privateKey, serverKey, endpoint C.jstring) C.jstring {
	clientLock.Lock()
	defer clientLock.Unlock()
	if runningClient != nil {
		return writeString(env, "WireGuard VPN is already running")
	}
	private, privateErr := ipcKey(readString(env, privateKey))
	peer, peerErr := ipcKey(readString(env, serverKey))
	remote, remoteErr := netip.ParseAddrPort(readString(env, endpoint))
	if privateErr != nil || peerErr != nil || remoteErr != nil || !remote.Addr().Is4() {
		return writeString(env, "Invalid WireGuard VPN configuration")
	}
	client, err := startClient(int(tunFD), int(socketFD), private, peer, remote)
	if err != nil {
		return writeString(env, err.Error())
	}
	runningClient = client
	return 0
}

func startClient(tunFD, socketFD int, private, peer string, remote netip.AddrPort) (*device.Device, error) {
	dup, err := unix.Dup(socketFD)
	if err != nil {
		return nil, err
	}
	file := os.NewFile(uintptr(dup), "wireguard-udp")
	packet, err := net.FilePacketConn(file)
	file.Close()
	if err != nil {
		return nil, err
	}
	udp, ok := packet.(*net.UDPConn)
	if !ok {
		packet.Close()
		return nil, errors.New("WireGuard requires a UDP socket")
	}
	fd, err := unix.Dup(tunFD)
	if err != nil {
		udp.Close()
		return nil, err
	}
	virtual, _, err := tun.CreateUnmonitoredTUNFromFD(fd)
	if err != nil {
		unix.Close(fd)
		udp.Close()
		return nil, err
	}
	used := false
	bind := &localBind{openSocket: func(uint16) (*net.UDPConn, error) {
		if used {
			return nil, net.ErrClosed
		}
		used = true
		return udp, nil
	}}
	wg := device.NewDevice(virtual, bind, device.NewLogger(device.LogLevelSilent, ""))
	config := fmt.Sprintf("private_key=%s\nreplace_peers=true\npublic_key=%s\nendpoint=%s\nallowed_ip=0.0.0.0/0\nallowed_ip=::/0\npersistent_keepalive_interval=25\n", private, peer, remote)
	if err := wg.IpcSet(config); err != nil {
		wg.Close()
		udp.Close()
		return nil, err
	}
	if err := wg.Up(); err != nil {
		wg.Close()
		udp.Close()
		return nil, err
	}
	return wg, nil
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_clientHandshakeTime
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_clientHandshakeTime(env *C.JNIEnv, receiver C.jobject) C.jlong {
	clientLock.Lock()
	defer clientLock.Unlock()
	if runningClient == nil {
		return 0
	}
	stats, err := runningClient.IpcGet()
	if err != nil {
		return 0
	}
	for _, line := range strings.Split(stats, "\n") {
		if seconds, found := strings.CutPrefix(line, "last_handshake_time_sec="); found {
			stamp, _ := strconv.ParseInt(seconds, 10, 64)
			return C.jlong(stamp)
		}
	}
	return 0
}

//export Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_stopClient
func Java_com_pyamsoft_tetherfi_wireguard_WireGuardNative_stopClient(env *C.JNIEnv, receiver C.jobject) {
	clientLock.Lock()
	defer clientLock.Unlock()
	if runningClient != nil {
		runningClient.Close()
		runningClient = nil
	}
}
