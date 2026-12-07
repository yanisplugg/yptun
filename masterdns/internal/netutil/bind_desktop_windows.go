//go:build windows

package netutil

import (
	"encoding/binary"
	"syscall"
)

// IP_UNICAST_IF (ws2ipdef.h): pins outbound IPv4 traffic on the socket to a specific interface index.
const ipUnicastIf = 31

func bindSocketToInterface(rc syscall.RawConn, index uint32) error {
	var buf [4]byte
	binary.BigEndian.PutUint32(buf[:], index)
	value := int(binary.LittleEndian.Uint32(buf[:]))

	var sockErr error
	if err := rc.Control(func(fd uintptr) {
		sockErr = syscall.SetsockoptInt(syscall.Handle(fd), syscall.IPPROTO_IP, ipUnicastIf, value)
	}); err != nil {
		return err
	}
	return sockErr
}
