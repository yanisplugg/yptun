// Package personanet собирает HTTP-клиент с TLS-отпечатком браузерного профиля
// и дроблением ClientHello для обхода SNI-DPI.
package personanet

import (
	"context"
	"net"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	tlsclient "github.com/bogdanfinn/tls-client"
	"golang.org/x/net/proxy"

	"github.com/samosvalishe/free-turn-proxy/internal/netconn"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
)

const (
	// clientHelloSplitAt - фоллбэк-offset разбиения, когда SNI не распарсился.
	clientHelloSplitAt = 6
	// Пауза между сегментами ClientHello (base + jitter) для антифингерпринта.
	clientHelloSplitDelay  = 20 * time.Millisecond
	clientHelloSplitJitter = 15 * time.Millisecond

	clientTimeoutSeconds = 20
)

// splitDialer дробит первый Write (TLS ClientHello) по границам внутри SNI.
type splitDialer struct {
	base net.Dialer
}

func (d *splitDialer) Dial(network, addr string) (net.Conn, error) {
	return d.DialContext(context.Background(), network, addr)
}

func (d *splitDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	c, err := d.base.DialContext(ctx, network, addr)
	if err != nil {
		return nil, err
	}
	return &netconn.MultiSplitWriteConn{
		Conn:            c,
		Delay:           clientHelloSplitDelay,
		Jitter:          clientHelloSplitJitter,
		FallbackSplitAt: clientHelloSplitAt,
	}, nil
}

// NewClient строит tls-client с ClientHello профиля поверх dialer без встроенного CookieJar.
func NewClient(profile browserprofile.Profile, dialer net.Dialer) (tlsclient.HttpClient, error) {
	return tlsclient.NewHttpClient(
		tlsclient.NewNoopLogger(),
		tlsclient.WithTimeoutSeconds(clientTimeoutSeconds),
		tlsclient.WithClientProfile(profile.ClientProfile()),
		tlsclient.WithProxyDialerFactory(func(_ string, timeout time.Duration, localAddr *net.TCPAddr, _ fhttp.Header, _ tlsclient.Logger) (proxy.ContextDialer, error) {
			base := dialer
			base.Timeout = timeout
			if localAddr != nil {
				base.LocalAddr = localAddr
			}
			return &splitDialer{base: base}, nil
		}),
	)
}
