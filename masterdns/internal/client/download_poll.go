package client

import (
	"encoding/binary"
	"strings"
	"sync"
	"time"

	"github.com/miekg/dns"

	DnsParser "masterdnsvpn-go/internal/dnsparser"
	Enums "masterdnsvpn-go/internal/enums"
	VpnProto "masterdnsvpn-go/internal/vpnproto"
)

const (
	downloadPollSequenceBit = 1 << 15
	downloadPollTimeout     = 350 * time.Millisecond
)

type downloadPoll struct {
	deadline time.Time
	key      balancerResolverSampleKey
	question string
}

type downloadPollWindow struct {
	mu          sync.Mutex
	pending     map[uint16]downloadPoll
	lastFull    time.Time
	pausedUntil time.Time
	size        int
	fullRun     int
	sent        int
	useful      int
	expired     int
}

func isDownloadPoll(packetType uint8, sequence uint16) bool {
	return packetType == Enums.PACKET_PING && sequence&downloadPollSequenceBit != 0
}

func (w *downloadPollWindow) backOff() {
	w.size = max(1, w.size/2)
	w.fullRun = 0
}

// Each poll opens a separate response slot even when the pool delivers only one answer per DNS query.
func (p *PingManager) fillDownloadPolls(now time.Time) {
	limit := p.client.cfg.DownloadPollWindow
	if limit == 0 || !p.client.SessionReady() {
		return
	}
	w := &p.download
	w.mu.Lock()
	defer w.mu.Unlock()
	lost := false
	for seq, poll := range w.pending {
		if !now.Before(poll.deadline) {
			delete(w.pending, seq)
			w.expired++
			lost = true
		}
	}
	if lost {
		w.backOff()
	}
	if now.Before(w.pausedUntil) || now.Sub(w.lastFull) > downloadPollTimeout {
		return
	}
	for len(w.pending) < w.size {
		seq := p.nextPingSequence() | downloadPollSequenceBit
		if !p.queuePing(seq) {
			break
		}
		w.pending[seq] = downloadPoll{deadline: now.Add(downloadPollTimeout)}
	}
}

func (p *PingManager) startDownloadPoll(seq uint16, packet []byte, remote, local string, now time.Time) bool {
	query, err := DnsParser.ParsePacketLite(packet)
	if err != nil || !query.HasQuestion {
		return false
	}
	w := &p.download
	w.mu.Lock()
	defer w.mu.Unlock()
	poll, ok := w.pending[seq]
	if !ok || !now.Before(poll.deadline) || now.Before(w.pausedUntil) || now.Sub(w.lastFull) > downloadPollTimeout {
		return false
	}
	poll.key = balancerResolverSampleKey{resolverAddr: remote, localAddr: local, dnsID: binary.BigEndian.Uint16(packet)}
	poll.question = query.FirstQuestion.Name
	poll.deadline = now.Add(downloadPollTimeout)
	w.pending[seq] = poll
	w.sent++
	return true
}

func (p *PingManager) observeDownloadReply(data []byte, remote, local string, pkt *VpnProto.Packet, now time.Time) {
	limit := p.client.cfg.DownloadPollWindow
	if limit == 0 || !p.client.SessionReady() || len(data) < 2 {
		return
	}
	full := pkt != nil && pkt.SessionID == p.client.sessionID && pkt.SessionCookie == p.client.sessionCookie &&
		pkt.PacketType == Enums.PACKET_STREAM_DATA && p.client.syncedDownloadMTU > 0 &&
		len(pkt.Payload)*4 >= p.client.syncedDownloadMTU*3
	key := balancerResolverSampleKey{resolverAddr: remote, localAddr: local, dnsID: binary.BigEndian.Uint16(data)}
	w := &p.download
	w.mu.Lock()
	if pkt == nil && len(data) >= 4 {
		rcode := int(data[3] & 0x0f)
		if rcode == dns.RcodeRefused || rcode == dns.RcodeServerFailure {
			if !now.Before(w.pausedUntil) {
				w.backOff()
			}
			w.pausedUntil = now.Add(downloadPollTimeout)
		}
	}
	if full {
		if w.pending == nil {
			w.pending = make(map[uint16]downloadPoll, limit)
		}
		if now.Sub(w.lastFull) > downloadPollTimeout && len(w.pending) == 0 {
			w.size = min(limit, 4)
			w.fullRun = 0
		}
		w.lastFull = now
	}
	for seq, poll := range w.pending {
		if poll.key != key {
			continue
		}
		response, err := DnsParser.ParsePacketLite(data)
		if err != nil || !response.HasQuestion || !strings.EqualFold(poll.question, response.FirstQuestion.Name) {
			continue
		}
		delete(w.pending, seq)
		if full {
			w.useful++
			w.fullRun++
			if w.fullRun >= w.size && w.size < limit {
				w.size++
				w.fullRun = 0
			}
		} else {
			w.backOff()
		}
		break
	}
	w.mu.Unlock()
	if full {
		select {
		case p.wakeCh <- struct{}{}:
		default:
		}
	}
}
