package dnsdial

import (
	"context"
	"net"
	"sync"
	"sync/atomic"
)

var (
	dohResolverOnce     sync.Once
	dohResolverInstance *DohResolver

	globalResolverOnce sync.Once
	globalDial         atomic.Pointer[dialFunc]
)

func sharedDohResolver() *DohResolver {
	dohResolverOnce.Do(func() {
		dohResolverInstance = NewDohResolver(nil)
	})
	return dohResolverInstance
}

// AppDialer возвращает net.Dialer с DNS-транспортом по mode (plain | doh | auto).
func AppDialer(mode string) net.Dialer {
	return buildDialer(mode, sharedDohResolver())
}

// InstallGlobalResolver устанавливает потокобезопасный делегирующий net.DefaultResolver.
func InstallGlobalResolver(mode string) {
	d := AppDialer(mode)
	if d.Resolver == nil || d.Resolver.Dial == nil {
		return
	}
	fn := d.Resolver.Dial
	globalDial.Store(&fn)
	globalResolverOnce.Do(func() {
		net.DefaultResolver = &net.Resolver{
			PreferGo: true,
			Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
				return (*globalDial.Load())(ctx, network, address)
			},
		}
	})
}
