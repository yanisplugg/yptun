package mdnsmobile

import (
	"context"
	"net"
	"testing"
	"time"

	mDNS "github.com/miekg/dns"

	"masterdnsvpn-go/internal/client"
	"masterdnsvpn-go/internal/config"
	DnsParser "masterdnsvpn-go/internal/dnsparser"
	domainMatcher "masterdnsvpn-go/internal/domainmatcher"
	Enums "masterdnsvpn-go/internal/enums"
	"masterdnsvpn-go/internal/security"
	VpnProto "masterdnsvpn-go/internal/vpnproto"
)

func TestProbeTunnelRoundTripThroughMiekgDNS(t *testing.T) {
	codec, err := security.NewCodec(1, "secret")
	if err != nil {
		t.Fatalf("NewCodec: %v", err)
	}
	matcher := domainMatcher.New([]string{"v.example.com"}, 0)

	dir := t.TempDir()
	mc, err := NewClient(dir, "v.example.com", "secret", EncryptionXOR, "127.0.0.1:5353", "127.0.0.1:18099", "", "")
	if err != nil {
		t.Fatalf("NewClient: %v", err)
	}
	if err := mc.writeConfigFiles(); err != nil {
		t.Fatalf("writeConfigFiles: %v", err)
	}
	app, err := client.Bootstrap(mc.configPath, "", config.ClientConfigOverrides{})
	if err != nil {
		t.Fatalf("Bootstrap: %v", err)
	}

	// Spin up an ephemeral UDP DNS server using MasterDnsVPN's own parser & response builder.
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("ListenPacket: %v", err)
	}
	defer pc.Close()

	go func() {
		buf := make([]byte, 4096)
		for {
			n, addr, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			req := append([]byte(nil), buf[:n]...)
			parsed, err := DnsParser.ParseDNSRequestLite(req)
			if err != nil || !parsed.HasQuestion {
				continue
			}
			decision := matcher.Match(parsed)
			if decision.Action != domainMatcher.ActionProcess {
				m := new(mDNS.Msg)
				_ = m.Unpack(req)
				resp := new(mDNS.Msg)
				resp.SetReply(m)
				rr, _ := mDNS.NewRR("www.google.com. 60 IN A 1.2.3.4")
				resp.Answer = append(resp.Answer, rr)
				out, _ := resp.Pack()
				_, _ = pc.WriteTo(out, addr)
				continue
			}
			vpnPkt, err := VpnProto.ParseInflatedFromLabels(decision.Labels, codec)
			if err != nil {
				continue
			}
			var respPkt VpnProto.Packet
			switch vpnPkt.PacketType {
			case Enums.PACKET_MTU_UP_REQ:
				var p [6]byte
				copy(p[:4], vpnPkt.Payload[1:5])
				p[4] = byte(len(vpnPkt.Payload) >> 8)
				p[5] = byte(len(vpnPkt.Payload))
				respPkt = VpnProto.Packet{SessionID: vpnPkt.SessionID, PacketType: Enums.PACKET_MTU_UP_RES, Payload: p[:]}
			case Enums.PACKET_MTU_DOWN_REQ:
				dl := int(vpnPkt.Payload[5])<<8 | int(vpnPkt.Payload[6])
				p := make([]byte, dl)
				copy(p[:4], vpnPkt.Payload[1:5])
				p[4] = byte(dl >> 8)
				p[5] = byte(dl)
				respPkt = VpnProto.Packet{SessionID: vpnPkt.SessionID, PacketType: Enums.PACKET_MTU_DOWN_RES, Payload: p}
			}
			rawResp, err := DnsParser.BuildVPNResponsePacket(req, decision.RequestName, respPkt, false)
			if err != nil {
				continue
			}
			_, _ = pc.WriteTo(rawResp, addr)
		}
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := probeTunnel(ctx, app, pc.LocalAddr().String()); err != nil {
		t.Fatalf("probeTunnel failed: %v", err)
	}
}
