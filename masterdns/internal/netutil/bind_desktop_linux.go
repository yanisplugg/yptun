//go:build linux && !android

package netutil

import (
	"net"
	"syscall"
)

func bindSocketToInterface(rc syscall.RawConn, index uint32) error {
	iface, err := net.InterfaceByIndex(int(index))
	if err != nil {
		return nil
	}
	_ = rc.Control(func(fd uintptr) {
		_ = syscall.BindToDevice(int(fd), iface.Name)
	})
	return nil
}
