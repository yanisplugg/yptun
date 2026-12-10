package client

import (
	"testing"
	"time"

	"masterdnsvpn-go/internal/config"
	DnsParser "masterdnsvpn-go/internal/dnsparser"
	Enums "masterdnsvpn-go/internal/enums"
	VpnProto "masterdnsvpn-go/internal/vpnproto"
)

func TestDownloadPollWindowGrowsOnFullRepliesAndShrinksOnPong(t *testing.T) {
	c := &Client{
		cfg:               config.ClientConfig{DownloadPollWindow: 8},
		sessionReady:      true,
		sessionID:         1,
		sessionCookie:     2,
		syncedDownloadMTU: 500,
	}
	p := newPingManager(c)
	now := time.Now()
	data, err := DnsParser.BuildTXTQuestionPacket("pull.example.com", Enums.DNS_RECORD_TYPE_TXT, 0)
	if err != nil {
		t.Fatal(err)
	}
	otherQuestion, err := DnsParser.BuildTXTQuestionPacket("other.example.com", Enums.DNS_RECORD_TYPE_TXT, 0)
	if err != nil {
		t.Fatal(err)
	}
	copy(otherQuestion[:2], data[:2])
	const remote, local = "127.0.0.1:53", "127.0.0.1:10053"
	full := VpnProto.Packet{SessionID: 1, SessionCookie: 2, PacketType: Enums.PACKET_STREAM_DATA, Payload: make([]byte, 500)}
	p.observeDownloadReply(data, remote, local, &full, now)
	if p.download.size != 4 {
		t.Fatalf("initial window = %d, want 4", p.download.size)
	}
	seq := uint16(downloadPollSequenceBit)
	for range 4 {
		p.download.pending[seq] = downloadPoll{deadline: now.Add(downloadPollTimeout)}
		if !p.startDownloadPoll(seq, data, remote, local, now) {
			t.Fatal("queued poll was rejected")
		}
		p.observeDownloadReply(data, remote, "other socket", &full, now)
		p.observeDownloadReply(otherQuestion, remote, local, &full, now)
		if len(p.download.pending) != 1 {
			t.Fatal("reply on a different socket consumed a poll slot")
		}
		p.observeDownloadReply(data, remote, local, &full, now)
	}
	if p.download.size != 5 || p.download.useful != 4 || len(p.download.pending) != 0 {
		t.Fatalf("successful replies: window=%d useful=%d pending=%d", p.download.size, p.download.useful, len(p.download.pending))
	}
	p.download.pending[seq] = downloadPoll{deadline: now.Add(downloadPollTimeout)}
	if !p.startDownloadPoll(seq, data, remote, local, now) {
		t.Fatal("queued poll was rejected")
	}
	pong := VpnProto.Packet{SessionID: 1, SessionCookie: 2, PacketType: Enums.PACKET_PONG}
	p.observeDownloadReply(data, remote, local, &pong, now)
	if p.download.size != 2 || len(p.download.pending) != 0 {
		t.Fatalf("after PONG: window=%d pending=%d", p.download.size, len(p.download.pending))
	}
	refused := append([]byte(nil), data...)
	refused[3] = 5
	p.observeDownloadReply(refused, remote, local, nil, now)
	p.download.pending[seq] = downloadPoll{deadline: now.Add(2 * downloadPollTimeout)}
	if p.startDownloadPoll(seq, data, remote, local, now.Add(time.Millisecond)) {
		t.Fatal("a queued poll was sent during the rate-limit pause")
	}
	p.fillDownloadPolls(now.Add(2 * downloadPollTimeout))
	if len(p.download.pending) != 0 || p.download.expired != 1 {
		t.Fatal("expired poll was not cleared after the download went idle")
	}
}
