package client

import (
	"context"
	"net"
	"testing"
	"time"

	DnsParser "masterdnsvpn-go/internal/dnsparser"
	"masterdnsvpn-go/internal/dnspool"
	Enums "masterdnsvpn-go/internal/enums"
	"masterdnsvpn-go/internal/logger"
	VpnProto "masterdnsvpn-go/internal/vpnproto"
)

func TestSmartPoolCopyDeliversDataAfterFirstAnswer(t *testing.T) {
	upstream, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer upstream.Close()
	pool, err := dnspool.StartPool(nil, dnspool.PoolOptions{Duplicate: 1}, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	if err := pool.Add(upstream.LocalAddr().String()); err != nil {
		t.Fatal(err)
	}
	poolAddr, err := net.ResolveUDPAddr("udp4", pool.Addr())
	if err != nil {
		t.Fatal(err)
	}
	socket, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer socket.Close()

	const name = "pull.example.com"
	query, err := DnsParser.BuildTXTQuestionPacket(name, Enums.DNS_RECORD_TYPE_TXT, 0)
	if err != nil {
		t.Fatal(err)
	}
	c := &Client{
		log:              logger.New("test", "error"),
		balancer:         NewBalancer(0, nil),
		encodedTXChannel: make(chan writerTask, 1),
	}
	c.SetSmartPoolCopies(2)
	ctx, cancel := context.WithCancel(context.Background())
	c.asyncWG.Add(1)
	go c.asyncWriterWorker(ctx, 0, socket)
	defer func() {
		cancel()
		c.asyncWG.Wait()
	}()
	c.encodedTXChannel <- writerTask{
		item:   &clientStreamTXPacket{PacketType: Enums.PACKET_STREAM_DATA_ACK},
		frames: []encodedOutboundDatagram{{addr: poolAddr, packet: query}},
	}

	deadline := time.Now().Add(2 * time.Second)
	_ = upstream.SetReadDeadline(deadline)
	_ = socket.SetReadDeadline(deadline)
	buf := make([]byte, 4096)
	for _, seq := range []uint16{11, 12} {
		n, relay, err := upstream.ReadFromUDP(buf)
		if err != nil {
			t.Fatalf("read query for packet %d: %v", seq, err)
		}
		q, err := DnsParser.ParsePacketLite(buf[:n])
		if err != nil || q.FirstQuestion.Name != name {
			t.Fatalf("copied question: %q, %v", q.FirstQuestion.Name, err)
		}
		resp, err := DnsParser.BuildVPNResponsePacket(buf[:n], name, VpnProto.Packet{
			PacketType: Enums.PACKET_STREAM_DATA, SessionID: 1, SessionCookie: 2,
			StreamID: 3, SequenceNum: seq, Payload: []byte{byte(seq)},
		}, false)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := upstream.WriteToUDP(resp, relay); err != nil {
			t.Fatal(err)
		}
		n, _, err = socket.ReadFromUDP(buf)
		if err != nil {
			t.Fatalf("read response for packet %d: %v", seq, err)
		}
		pkt, err := DnsParser.ExtractVPNResponse(buf[:n], false)
		if err != nil || pkt.SequenceNum != seq {
			t.Fatalf("packet %d: got seq=%d, error=%v", seq, pkt.SequenceNum, err)
		}
	}
}
