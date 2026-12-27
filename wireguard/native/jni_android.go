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
	"net/netip"
	"sync"
	"syscall"
	"unsafe"
)

var (
	gatewayLock    sync.Mutex
	runningGateway *gateway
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
