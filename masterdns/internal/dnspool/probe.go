package dnspool

import (
	"bytes"
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	multidns "github.com/hiddify/hmrd_multi_resolver_dns"
	mDNS "github.com/miekg/dns"

	"masterdnsvpn-go/internal/netutil"
)

// ProbeTimeout bounds one DNS or tunnel probe round-trip.
const ProbeTimeout = 2500 * time.Millisecond

// Shared DoH probe transport with protected dialing so concurrent probes reuse TLS/H2 handshakes
// without leaking sockets or bypassing the VPN protection hook.
var (
	probeHTTPOnce   sync.Once
	probeHTTPClient *http.Client
)

func getProbeHTTPClient() *http.Client {
	probeHTTPOnce.Do(func() {
		d := netutil.NewProtectedDialer(ProbeTimeout)
		tr := &http.Transport{
			ForceAttemptHTTP2:   true,
			IdleConnTimeout:     30 * time.Second,
			TLSHandshakeTimeout: ProbeTimeout,
			DialContext:         d.DialContext,
		}
		probeHTTPClient = &http.Client{
			Transport: tr,
			Timeout:   ProbeTimeout,
		}
	})
	return probeHTTPClient
}

// ProtectedDialFunc returns the multidns.DialFunc used by pool sockets and probes so Android
// VpnService.protect() and desktop physical-interface binding apply to every transport.
func ProtectedDialFunc() multidns.DialFunc {
	d := netutil.NewProtectedDialer(ProbeTimeout)
	return func(ctx context.Context, network, address string) (net.Conn, error) {
		return d.DialContext(ctx, network, address)
	}
}

// QueryType maps a DNS record name (a, aaaa, txt, ...) to its miekg/dns type.
func QueryType(record string) uint16 {
	switch strings.ToLower(strings.TrimSpace(record)) {
	case "aaaa":
		return mDNS.TypeAAAA
	case "cname":
		return mDNS.TypeCNAME
	case "mx":
		return mDNS.TypeMX
	case "ns":
		return mDNS.TypeNS
	case "ptr":
		return mDNS.TypePTR
	case "soa":
		return mDNS.TypeSOA
	case "srv":
		return mDNS.TypeSRV
	case "txt":
		return mDNS.TypeTXT
	default:
		return mDNS.TypeA
	}
}

// BuildQuery builds a recursive DNS question for domain and qtype.
func BuildQuery(name string, qtype uint16) *mDNS.Msg {
	m := new(mDNS.Msg)
	m.SetQuestion(mDNS.Fqdn(name), qtype)
	m.RecursionDesired = true
	return m
}

// Probe sends one plain DNS query for name to resolver through the protected transport.
func Probe(ctx context.Context, resolver, name string, qtype uint16) (*mDNS.Msg, error) {
	return Exchange(ctx, resolver, BuildQuery(name, qtype))
}

// Exchange sends one DNS query to a resolver ("1.1.1.1:53", "tcp://...", "dot://...", "https://...")
// within ProbeTimeout using the protected dialer.
func Exchange(ctx context.Context, resolver string, query *mDNS.Msg) (*mDNS.Msg, error) {
	cfg, err := multidns.ParseResolverURL(resolver)
	if err != nil {
		return nil, err
	}
	probeCtx, cancel := context.WithTimeout(ctx, ProbeTimeout)
	defer cancel()

	if cfg.Protocol == multidns.ProtoDoH {
		return exchangeDoH(probeCtx, cfg.Address, query)
	}

	dialNet := "udp"
	switch cfg.Protocol {
	case multidns.ProtoTCP, multidns.ProtoDoT:
		dialNet = "tcp"
	}

	d := netutil.NewProtectedDialer(ProbeTimeout)
	rawConn, err := d.DialContext(probeCtx, dialNet, cfg.Address)
	if err != nil {
		return nil, err
	}
	conn := rawConn
	if cfg.Protocol == multidns.ProtoDoT {
		host, _, _ := net.SplitHostPort(cfg.Address)
		tlsConn := tls.Client(rawConn, &tls.Config{ServerName: host})
		if err := tlsConn.HandshakeContext(probeCtx); err != nil {
			_ = rawConn.Close()
			return nil, err
		}
		conn = tlsConn
	}
	dconn := &mDNS.Conn{Conn: conn}
	defer dconn.Close()

	if cfg.Protocol == multidns.ProtoUDP {
		if opt := query.IsEdns0(); opt != nil && opt.UDPSize() >= mDNS.MinMsgSize {
			dconn.UDPSize = opt.UDPSize()
		}
	}
	if dl, ok := probeCtx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	}
	if err := dconn.WriteMsg(query); err != nil {
		return nil, err
	}
	return dconn.ReadMsg()
}

func exchangeDoH(ctx context.Context, endpoint string, query *mDNS.Msg) (*mDNS.Msg, error) {
	wire, err := query.Pack()
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(wire))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Accept", "application/dns-message")
	resp, err := getProbeHTTPClient().Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		_, _ = io.Copy(io.Discard, resp.Body)
		return nil, fmt.Errorf("doh status %d", resp.StatusCode)
	}
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	out := new(mDNS.Msg)
	if err := out.Unpack(body); err != nil {
		return nil, err
	}
	return out, nil
}

// CheckAnswer verifies that a resolver returned at least one DNS answer record without error.
func CheckAnswer(resolver string, response *mDNS.Msg, err error) error {
	if err != nil {
		return err
	}
	if response == nil || len(response.Answer) == 0 {
		return fmt.Errorf("no answer records from resolver %s", resolver)
	}
	return nil
}
