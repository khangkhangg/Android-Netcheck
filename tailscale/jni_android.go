package main

/*
#include <jni.h>
#include <stdlib.h>

static const char *chars(JNIEnv *env, jstring s) { return (*env)->GetStringUTFChars(env, s, NULL); }
static void release(JNIEnv *env, jstring s, const char *c) { (*env)->ReleaseStringUTFChars(env, s, c); }
static jbyteArray bytes(JNIEnv *env, const void *data, int size) {
	jbyteArray out = (*env)->NewByteArray(env, size);
	if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, size, data);
	return out;
}
*/
import "C"

import (
	"encoding/json"
	"net"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"
	"unsafe"

	"tailscale.com/net/netmon"
)

var (
	mu      sync.Mutex
	current *node
	client  *tunnel
	other   *pipe
	links   atomic.Pointer[[]netmon.Interface]
)

func main() {}

// Android refuses the netlink call behind net.Interfaces, so Kotlin passes the list.
func init() {
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		if l := links.Load(); l != nil {
			return *l, nil
		}
		return nil, nil
	})
}

func text(env *C.JNIEnv, s C.jstring) string {
	c := C.chars(env, s)
	defer C.release(env, s, c)
	return C.GoString(c)
}

func result(env *C.JNIEnv, b []byte) C.jbyteArray {
	return C.bytes(env, unsafe.Pointer(unsafe.SliceData(b)), C.int(len(b)))
}

func get() *node {
	mu.Lock()
	defer mu.Unlock()
	return current
}

//export Java_org_netcheck_app_tailscale_Native_start
func Java_org_netcheck_app_tailscale_Native_start(env *C.JNIEnv, _ C.jobject, dir, hostname C.jstring) C.jbyteArray {
	mu.Lock()
	defer mu.Unlock()
	n, err := startNode(text(env, dir), text(env, hostname))
	if err != nil {
		return started(env, nil, err)
	}
	current = n
	return started(env, &n.relay, nil)
}

func started(env *C.JNIEnv, r *relay, err error) C.jbyteArray {
	var out struct {
		Port   int    `json:"port"`
		User   string `json:"user"`
		Secret string `json:"secret"`
		Error  string `json:"error"`
	}
	if err != nil {
		out.Error = err.Error()
	} else {
		out.Port, out.User, out.Secret = r.port(), socksUser, r.secret
	}
	b, _ := json.Marshal(out)
	return result(env, b)
}

//export Java_org_netcheck_app_tailscale_Native_stop
func Java_org_netcheck_app_tailscale_Native_stop(*C.JNIEnv, C.jobject) {
	mu.Lock()
	defer mu.Unlock()
	if current != nil {
		current.stop()
		current = nil
	}
}

//export Java_org_netcheck_app_tailscale_Native_next
func Java_org_netcheck_app_tailscale_Native_next(env *C.JNIEnv, _ C.jobject) C.jbyteArray {
	n := get()
	if n == nil {
		return 0
	}
	b := n.next()
	if b == nil {
		return 0
	}
	return result(env, b)
}

//export Java_org_netcheck_app_tailscale_Native_login
func Java_org_netcheck_app_tailscale_Native_login(*C.JNIEnv, C.jobject) {
	if n := get(); n != nil {
		n.login()
	}
}

//export Java_org_netcheck_app_tailscale_Native_logout
func Java_org_netcheck_app_tailscale_Native_logout(*C.JNIEnv, C.jobject) C.jboolean {
	if n := get(); n != nil && n.logout() == nil {
		return 1
	}
	return 0
}

//export Java_org_netcheck_app_tailscale_Native_network
func Java_org_netcheck_app_tailscale_Native_network(env *C.JNIEnv, _ C.jobject, interfaces, defaultName C.jstring) {
	var in []struct {
		Name  string
		Index int
		MTU   int
		Flags int
		Addrs []string
	}
	json.Unmarshal([]byte(text(env, interfaces)), &in)
	list := make([]netmon.Interface, 0, len(in))
	for _, i := range in {
		addrs := []net.Addr{}
		for _, a := range i.Addrs {
			if p, err := netip.ParsePrefix(a); err == nil {
				addrs = append(addrs, &net.IPNet{IP: p.Addr().AsSlice(), Mask: net.CIDRMask(p.Bits(), p.Addr().BitLen())})
			}
		}
		list = append(list, netmon.Interface{
			Interface: &net.Interface{Name: i.Name, Index: i.Index, MTU: i.MTU, Flags: net.Flags(i.Flags)},
			AltAddrs:  addrs,
		})
	}
	links.Store(&list)
	netmon.UpdateLastKnownDefaultRouteInterface(text(env, defaultName))
	if n := get(); n != nil {
		n.srv.Sys().NetMon.Get().InjectEvent()
	}
}

//export Java_org_netcheck_app_tailscale_Native_tunnelStart
func Java_org_netcheck_app_tailscale_Native_tunnelStart(env *C.JNIEnv, _ C.jobject, config C.jstring) C.jbyteArray {
	mu.Lock()
	defer mu.Unlock()
	t, err := startTunnel([]byte(text(env, config)))
	if err != nil {
		return started(env, nil, err)
	}
	client = t
	return started(env, &t.relay, nil)
}

//export Java_org_netcheck_app_tailscale_Native_tunnelStop
func Java_org_netcheck_app_tailscale_Native_tunnelStop(*C.JNIEnv, C.jobject) {
	mu.Lock()
	defer mu.Unlock()
	if client != nil {
		client.stop()
		client = nil
	}
}

//export Java_org_netcheck_app_tailscale_Native_tunnelUpdate
func Java_org_netcheck_app_tailscale_Native_tunnelUpdate(env *C.JNIEnv, _ C.jobject, settings C.jstring) {
	mu.Lock()
	defer mu.Unlock()
	if client != nil {
		client.update(text(env, settings))
	}
}

//export Java_org_netcheck_app_tailscale_Native_tunnelAnswered
func Java_org_netcheck_app_tailscale_Native_tunnelAnswered(*C.JNIEnv, C.jobject) C.jlong {
	mu.Lock()
	defer mu.Unlock()
	if client == nil {
		return 0
	}
	return C.jlong(client.answered())
}

//export Java_org_netcheck_app_tailscale_Native_newKeys
func Java_org_netcheck_app_tailscale_Native_newKeys(env *C.JNIEnv, _ C.jobject) C.jbyteArray {
	b, err := newKeys()
	if err != nil {
		return 0
	}
	return result(env, b)
}

//export Java_org_netcheck_app_tailscale_Native_pipeStart
func Java_org_netcheck_app_tailscale_Native_pipeStart(env *C.JNIEnv, _ C.jobject, fd C.jint, config C.jstring) C.jbyteArray {
	mu.Lock()
	defer mu.Unlock()
	p, err := startPipe(os.NewFile(uintptr(fd), "vpn"), []byte(text(env, config)))
	if err != nil {
		return started(env, nil, err)
	}
	other = p
	return started(env, &p.relay, nil)
}

//export Java_org_netcheck_app_tailscale_Native_pipeStop
func Java_org_netcheck_app_tailscale_Native_pipeStop(*C.JNIEnv, C.jobject) {
	mu.Lock()
	defer mu.Unlock()
	if other != nil {
		other.stop()
		other = nil
	}
}
