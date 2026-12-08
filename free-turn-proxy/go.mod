module github.com/samosvalishe/free-turn-proxy

go 1.27

godebug multipathtcp=0

require (
	github.com/amnezia-vpn/amneziawg-go/v3 v3.1.20261116
	github.com/bogdanfinn/fhttp v0.7.3
	github.com/bogdanfinn/tls-client v1.18.1
	github.com/cbeuw/connutil v1.0.1
	github.com/google/uuid v1.6.0
	github.com/miekg/dns v1.1.73
	github.com/pion/dtls/v3 v3.1.16
	github.com/pion/logging v0.2.4
	github.com/pion/stun/v4 v4.0.1
	github.com/pion/transport/v5 v5.1.6
	github.com/pion/turn/v5 v5.1.4
	github.com/xtaci/kcp-go/v5 v5.7.11
	github.com/xtaci/smux v1.5.62
	golang.org/x/crypto v0.59.0
	golang.org/x/crypto/x509roots/fallback v0.0.0-20261202032733-168022f7de66
	golang.org/x/net v0.63.0
)

require (
	github.com/andybalholm/brotli v1.3.0 // indirect
	github.com/bdandy/go-errors v1.2.2 // indirect
	github.com/bdandy/go-socks4 v1.2.3 // indirect
	github.com/bogdanfinn/quic-go-utls v1.0.13-utls // indirect
	github.com/bogdanfinn/utls v1.8.2-barnius // indirect
	github.com/bogdanfinn/websocket v1.5.9-barnius // indirect
	github.com/emmansun/gmsm v0.45.4 // indirect
	github.com/google/go-cmp v0.7.0 // indirect
	github.com/juju/ratelimit v1.0.2 // indirect
	github.com/klauspost/compress v1.20.5 // indirect
	github.com/klauspost/cpuid/v2 v2.4.2 // indirect
	github.com/klauspost/reedsolomon v1.14.2 // indirect
	github.com/molecule-man/go-brrr v1.3.1 // indirect
	github.com/pion/randutil v0.1.0 // indirect
	github.com/pkg/errors v0.9.1 // indirect
	github.com/puzpuzpuz/xsync/v4 v4.5.0 // indirect
	github.com/quic-go/qpack v0.6.0 // indirect
	github.com/tam7t/hpkp v0.0.0-20160821193359-2b70b4024ed5 // indirect
	github.com/wlynxg/anet v0.0.5 // indirect
	golang.org/x/mobile v0.0.0-20261117202452-47699113848a // indirect
	golang.org/x/mod v0.43.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/sys v0.50.0 // indirect
	golang.org/x/text v0.44.0 // indirect
	golang.org/x/time v0.16.0 // indirect
	golang.org/x/tools v0.53.0 // indirect
	golang.zx2c4.com/wintun v0.0.0-20230126152724-0fa3db229ce2 // indirect
)

tool golang.org/x/mobile/cmd/gobind
