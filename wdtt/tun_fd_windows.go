//go:build windows

package wdtt

import (
	"fmt"
	"os"
)

func recvTunFD(sockPath string) (*os.File, error) {
	return nil, fmt.Errorf("recvTunFD is not supported on windows (sock=%s)", sockPath)
}
