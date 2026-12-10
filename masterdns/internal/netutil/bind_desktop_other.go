//go:build (!windows && !linux) || android

package netutil

import "syscall"

func bindSocketToInterface(_ syscall.RawConn, _ uint32) error { return nil }
