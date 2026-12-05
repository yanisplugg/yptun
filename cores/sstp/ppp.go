package sstp

import (
	"crypto/des"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha1"
	"encoding/binary"
	"errors"
	"fmt"
	"net/netip"
	"strings"
	"unicode/utf16"

	"golang.org/x/crypto/md4"
)

const (
	pppProtoIPv4   uint16 = 0x0021
	pppProtoIPCP   uint16 = 0x8021
	pppProtoIPv6CP uint16 = 0x8057
	pppProtoCCP    uint16 = 0x80FD
	pppProtoLCP    uint16 = 0xC021
	pppProtoPAP    uint16 = 0xC023
	pppProtoCHAP   uint16 = 0xC223
	pppProtoEAP    uint16 = 0xC227

	// LCP / IPCP codes
	pppCodeConfReq    byte = 1
	pppCodeConfAck    byte = 2
	pppCodeConfNak    byte = 3
	pppCodeConfRej    byte = 4
	pppCodeTermReq    byte = 5
	pppCodeTermAck    byte = 6
	pppCodeCodeRej    byte = 7
	pppCodeProtoRej   byte = 8
	pppCodeEchoReq    byte = 9
	pppCodeEchoReply  byte = 10

	// CHAP codes
	chapCodeChallenge byte = 1
	chapCodeResponse  byte = 2
	chapCodeSuccess   byte = 3
	chapCodeFailure   byte = 4

	// PAP codes
	papCodeAuthReq byte = 1
	papCodeAuthAck byte = 2
	papCodeAuthNak byte = 3

	chapAlgMD5      byte = 0x05
	chapAlgMSCHAPv2 byte = 0x81

	lcpOptMRU          byte = 1
	lcpOptAsyncMap     byte = 2
	lcpOptAuthProto    byte = 3
	lcpOptMagicNumber  byte = 5
	lcpOptPFC          byte = 7
	lcpOptACFC         byte = 8

	ipcpOptVJComp byte = 2
	ipcpOptIPAddr byte = 3
	ipcpOptDNS1   byte = 129
	ipcpOptDNS2   byte = 131
)

type pppOption struct {
	typ  byte
	data []byte
}

func wrapPPPFrame(proto uint16, payload []byte) []byte {
	out := make([]byte, 4+len(payload))
	out[0] = 0xFF
	out[1] = 0x03
	binary.BigEndian.PutUint16(out[2:4], proto)
	copy(out[4:], payload)
	return out
}

func unwrapPPPFrame(frame []byte) (proto uint16, payload []byte, ok bool) {
	off := 0
	if len(frame) >= 2 && frame[0] == 0xFF && frame[1] == 0x03 {
		off = 2
	}
	if off >= len(frame) {
		return 0, nil, false
	}
	if frame[off]&0x01 == 0x01 {
		// Compressed 1-byte protocol ID (e.g. 0x21 for IPv4)
		return uint16(frame[off]), frame[off+1:], true
	}
	if off+2 > len(frame) {
		return 0, nil, false
	}
	return binary.BigEndian.Uint16(frame[off : off+2]), frame[off+2:], true
}

func encodeOptions(opts []pppOption) []byte {
	total := 0
	for _, o := range opts {
		total += 2 + len(o.data)
	}
	out := make([]byte, total)
	off := 0
	for _, o := range opts {
		out[off] = o.typ
		out[off+1] = byte(2 + len(o.data))
		copy(out[off+2:], o.data)
		off += 2 + len(o.data)
	}
	return out
}

func decodeOptions(b []byte) ([]pppOption, error) {
	var out []pppOption
	off := 0
	for off < len(b) {
		if off+2 > len(b) {
			return nil, errors.New("ppp: truncated option header")
		}
		typ := b[off]
		l := int(b[off+1])
		if l < 2 || off+l > len(b) {
			return nil, fmt.Errorf("ppp: invalid option length %d", l)
		}
		d := make([]byte, l-2)
		copy(d, b[off+2:off+l])
		out = append(out, pppOption{typ: typ, data: d})
		off += l
	}
	return out, nil
}

func encodePPPControl(code, id byte, data []byte) []byte {
	out := make([]byte, 4+len(data))
	out[0] = code
	out[1] = id
	binary.BigEndian.PutUint16(out[2:4], uint16(len(out)))
	copy(out[4:], data)
	return out
}

func decodePPPControl(b []byte) (code, id byte, body []byte, ok bool) {
	if len(b) < 4 {
		return 0, 0, nil, false
	}
	l := int(binary.BigEndian.Uint16(b[2:4]))
	if l < 4 || l > len(b) {
		return 0, 0, nil, false
	}
	return b[0], b[1], b[4:l], true
}

type pppSession struct {
	username string
	password string
	sendPPP  func(proto uint16, payload []byte) error
	onLog    func(format string, args ...any)

	// callbacks
	onHLAK   func(hlak [32]byte)
	onIPCPUp func(localIP, dns1, dns2 netip.Addr)
	onError  func(err error)

	magic        uint32
	lcpSentAck   bool
	lcpGotAck    bool
	lcpOpened    bool
	nextID       byte
	lcpReqID     byte
	papReqID     byte
	expectAuth   bool
	wantPAP      bool
	chapAlg      byte
	lastHLAK     [32]byte
	authDone     bool
	cryptoSent   bool

	ipcpReqID     byte
	ipcpStarted   bool
	ipcpSentAck   bool
	ipcpGotAck    bool
	ipcpOpened    bool
	reqIP         [4]byte
	reqDNS1       [4]byte
	reqDNS2       [4]byte
	useDNS1       bool
	useDNS2       bool
	peerIP        [4]byte
}

func newPPPSession(
	username, password string,
	sendPPP func(proto uint16, payload []byte) error,
	onLog func(format string, args ...any),
	onHLAK func(hlak [32]byte),
	onIPCPUp func(localIP, dns1, dns2 netip.Addr),
	onError func(err error),
) *pppSession {
	var mag [4]byte
	_, _ = rand.Read(mag[:])
	magic := binary.BigEndian.Uint32(mag[:])
	if magic == 0 {
		magic = 0x12345678
	}
	return &pppSession{
		username: username,
		password: password,
		sendPPP:  sendPPP,
		onLog:    onLog,
		onHLAK:   onHLAK,
		onIPCPUp: onIPCPUp,
		onError:  onError,
		magic:    magic,
		useDNS1:  true,
		useDNS2:  true,
	}
}

func (p *pppSession) allocID() byte {
	p.nextID++
	return p.nextID
}

func (p *pppSession) start() error {
	return p.sendLCPConfReq()
}

func (p *pppSession) sendLCPConfReq() error {
	p.lcpReqID = p.allocID()
	mru := []byte{0x05, 0xDC} // 1500
	var magic [4]byte
	binary.BigEndian.PutUint32(magic[:], p.magic)
	data := encodeOptions([]pppOption{
		{typ: lcpOptMRU, data: mru},
		{typ: lcpOptMagicNumber, data: magic[:]},
	})
	return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfReq, p.lcpReqID, data))
}

func (p *pppSession) sendEchoReply(id byte, payload []byte) error {
	resp := make([]byte, 4)
	binary.BigEndian.PutUint32(resp, p.magic)
	if len(payload) > 4 {
		resp = append(resp, payload[4:]...)
	}
	return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeEchoReply, id, resp))
}

func (p *pppSession) sendProtoReject(proto uint16, payload []byte) error {
	data := make([]byte, 2+len(payload))
	binary.BigEndian.PutUint16(data[0:2], proto)
	copy(data[2:], payload)
	if len(data) > 1400 {
		data = data[:1400]
	}
	return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeProtoRej, p.allocID(), data))
}

func (p *pppSession) handleLCP(payload []byte) error {
	code, id, body, ok := decodePPPControl(payload)
	if !ok {
		return nil
	}
	switch code {
	case pppCodeConfReq:
		opts, err := decodeOptions(body)
		if err != nil {
			return err
		}
		var rejOpts, nakOpts []pppOption
		for _, o := range opts {
			switch o.typ {
			case lcpOptMRU, lcpOptAsyncMap, lcpOptMagicNumber, lcpOptPFC, lcpOptACFC:
				// accept
			case lcpOptAuthProto:
				if len(o.data) < 2 {
					rejOpts = append(rejOpts, o)
					continue
				}
				p.expectAuth = true
				ap := binary.BigEndian.Uint16(o.data[0:2])
				switch ap {
				case pppProtoPAP:
					p.wantPAP = true
				case pppProtoCHAP:
					if len(o.data) >= 3 && (o.data[2] == chapAlgMSCHAPv2 || o.data[2] == chapAlgMD5) {
						p.wantPAP = false
						p.chapAlg = o.data[2]
					} else {
						// Prefer MS-CHAPv2
						nakOpts = append(nakOpts, pppOption{typ: lcpOptAuthProto, data: []byte{0xC2, 0x23, chapAlgMSCHAPv2}})
					}
				case pppProtoEAP:
					// Ask peer to use MS-CHAPv2 instead of EAP.
					nakOpts = append(nakOpts, pppOption{typ: lcpOptAuthProto, data: []byte{0xC2, 0x23, chapAlgMSCHAPv2}})
				default:
					nakOpts = append(nakOpts, pppOption{typ: lcpOptAuthProto, data: []byte{0xC2, 0x23, chapAlgMSCHAPv2}})
				}
			default:
				rejOpts = append(rejOpts, o)
			}
		}
		if len(rejOpts) > 0 {
			return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfRej, id, encodeOptions(rejOpts)))
		}
		if len(nakOpts) > 0 {
			return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfNak, id, encodeOptions(nakOpts)))
		}
		if err := p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfAck, id, body)); err != nil {
			return err
		}
		p.lcpSentAck = true
		return p.maybeLCPOpened()

	case pppCodeConfAck:
		if id == p.lcpReqID {
			p.lcpGotAck = true
			return p.maybeLCPOpened()
		}

	case pppCodeConfNak, pppCodeConfRej:
		// Resend minimal LCP Configure-Request (Magic only) if needed.
		p.lcpReqID = p.allocID()
		var magic [4]byte
		binary.BigEndian.PutUint32(magic[:], p.magic)
		data := encodeOptions([]pppOption{{typ: lcpOptMagicNumber, data: magic[:]}})
		return p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfReq, p.lcpReqID, data))

	case pppCodeEchoReq:
		return p.sendEchoReply(id, body)

	case pppCodeTermReq:
		_ = p.sendPPP(pppProtoLCP, encodePPPControl(pppCodeTermAck, id, nil))
		return errors.New("ppp: peer sent LCP Terminate-Request")
	}
	return nil
}

func (p *pppSession) maybeLCPOpened() error {
	if p.lcpOpened || !p.lcpSentAck || !p.lcpGotAck {
		return nil
	}
	p.lcpOpened = true
	p.onLog("ppp: LCP opened (expectAuth=%v pap=%v chapAlg=0x%02x)", p.expectAuth, p.wantPAP, p.chapAlg)
	if !p.expectAuth {
		return p.finishAuth([32]byte{})
	}
	if p.wantPAP {
		return p.sendPAPAuthReq()
	}
	return nil
}

func (p *pppSession) finishAuth(hlak [32]byte) error {
	if !p.cryptoSent && p.onHLAK != nil {
		p.cryptoSent = true
		p.onHLAK(hlak)
	}
	p.authDone = true
	return p.maybeStartIPCP()
}

func (p *pppSession) sendPAPAuthReq() error {
	p.papReqID = p.allocID()
	u := []byte(p.username)
	pw := []byte(p.password)
	if len(u) > 255 {
		u = u[:255]
	}
	if len(pw) > 255 {
		pw = pw[:255]
	}
	data := make([]byte, 1+len(u)+1+len(pw))
	data[0] = byte(len(u))
	copy(data[1:], u)
	data[1+len(u)] = byte(len(pw))
	copy(data[1+len(u)+1:], pw)
	return p.sendPPP(pppProtoPAP, encodePPPControl(papCodeAuthReq, p.papReqID, data))
}

func (p *pppSession) handlePAP(payload []byte) error {
	code, _, body, ok := decodePPPControl(payload)
	if !ok {
		return nil
	}
	switch code {
	case papCodeAuthAck:
		p.onLog("ppp: PAP authenticated")
		return p.finishAuth([32]byte{})
	case papCodeAuthNak:
		msg := ""
		if len(body) > 1 && int(body[0])+1 <= len(body) {
			msg = string(body[1 : 1+int(body[0])])
		}
		return fmt.Errorf("ppp: PAP authentication failed: %s", strings.TrimSpace(msg))
	}
	return nil
}

func (p *pppSession) handleCHAP(payload []byte) error {
	code, id, body, ok := decodePPPControl(payload)
	if !ok {
		return nil
	}
	switch code {
	case chapCodeChallenge:
		if len(body) < 1 {
			return errors.New("ppp: empty CHAP challenge")
		}
		valLen := int(body[0])
		if 1+valLen > len(body) {
			return errors.New("ppp: truncated CHAP challenge")
		}
		chal := body[1 : 1+valLen]
		return p.respondCHAP(id, chal)

	case chapCodeSuccess:
		p.onLog("ppp: CHAP authenticated")
		return p.finishAuth(p.lastHLAK)

	case chapCodeFailure:
		return fmt.Errorf("ppp: CHAP authentication failed (%s)", strings.TrimSpace(string(body)))
	}
	return nil
}

func (p *pppSession) respondCHAP(id byte, chal []byte) error {
	userBytes := []byte(p.username)
	if p.chapAlg == chapAlgMD5 {
		h := md5.New()
		h.Write([]byte{id})
		h.Write([]byte(p.password))
		h.Write(chal)
		digest := h.Sum(nil)
		body := make([]byte, 1+len(digest)+len(userBytes))
		body[0] = byte(len(digest))
		copy(body[1:], digest)
		copy(body[1+len(digest):], userBytes)
		p.lastHLAK = [32]byte{}
		return p.sendPPP(pppProtoCHAP, encodePPPControl(chapCodeResponse, id, body))
	}

	if len(chal) != 16 {
		return fmt.Errorf("ppp: expected 16-byte MS-CHAPv2 challenge, got %d", len(chal))
	}
	var authChal [16]byte
	copy(authChal[:], chal)
	var peerChal [16]byte
	_, _ = rand.Read(peerChal[:])

	ntResp, hlak := mschapv2Compute(authChal, peerChal, p.username, p.password)
	p.lastHLAK = hlak

	// Value: PeerChallenge(16) + Reserved(8) + NTResponse(24) + Flags(1) = 49 bytes
	body := make([]byte, 1+49+len(userBytes))
	body[0] = 49
	copy(body[1:17], peerChal[:])
	// body[17:25] = zeros
	copy(body[25:49], ntResp[:])
	// body[49] = 0 (Flags)
	copy(body[50:], userBytes)
	return p.sendPPP(pppProtoCHAP, encodePPPControl(chapCodeResponse, id, body))
}

func (p *pppSession) maybeStartIPCP() error {
	if p.ipcpStarted || !p.lcpOpened || !p.authDone {
		return nil
	}
	p.ipcpStarted = true
	return p.sendIPCPConfReq()
}

func (p *pppSession) sendIPCPConfReq() error {
	p.ipcpReqID = p.allocID()
	opts := []pppOption{{typ: ipcpOptIPAddr, data: p.reqIP[:]}}
	if p.useDNS1 {
		opts = append(opts, pppOption{typ: ipcpOptDNS1, data: p.reqDNS1[:]})
	}
	if p.useDNS2 {
		opts = append(opts, pppOption{typ: ipcpOptDNS2, data: p.reqDNS2[:]})
	}
	return p.sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfReq, p.ipcpReqID, encodeOptions(opts)))
}

func (p *pppSession) handleIPCP(payload []byte) error {
	code, id, body, ok := decodePPPControl(payload)
	if !ok {
		return nil
	}
	switch code {
	case pppCodeConfReq:
		opts, err := decodeOptions(body)
		if err != nil {
			return err
		}
		var rejOpts []pppOption
		for _, o := range opts {
			switch o.typ {
			case ipcpOptIPAddr:
				if len(o.data) == 4 {
					copy(p.peerIP[:], o.data)
				} else {
					rejOpts = append(rejOpts, o)
				}
			default:
				// Reject VJ compression (0x02) and unknown IPCP options so raw IPv4 frames are sent.
				rejOpts = append(rejOpts, o)
			}
		}
		if len(rejOpts) > 0 {
			return p.sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfRej, id, encodeOptions(rejOpts)))
		}
		if err := p.sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfAck, id, body)); err != nil {
			return err
		}
		p.ipcpSentAck = true
		return p.maybeIPCPOpened()

	case pppCodeConfNak:
		opts, err := decodeOptions(body)
		if err != nil {
			return err
		}
		for _, o := range opts {
			if len(o.data) != 4 {
				continue
			}
			switch o.typ {
			case ipcpOptIPAddr:
				copy(p.reqIP[:], o.data)
			case ipcpOptDNS1:
				copy(p.reqDNS1[:], o.data)
			case ipcpOptDNS2:
				copy(p.reqDNS2[:], o.data)
			}
		}
		return p.sendIPCPConfReq()

	case pppCodeConfRej:
		opts, err := decodeOptions(body)
		if err != nil {
			return err
		}
		for _, o := range opts {
			switch o.typ {
			case ipcpOptDNS1:
				p.useDNS1 = false
			case ipcpOptDNS2:
				p.useDNS2 = false
			}
		}
		return p.sendIPCPConfReq()

	case pppCodeConfAck:
		if id == p.ipcpReqID {
			opts, err := decodeOptions(body)
			if err == nil {
				for _, o := range opts {
					if len(o.data) != 4 {
						continue
					}
					switch o.typ {
					case ipcpOptIPAddr:
						copy(p.reqIP[:], o.data)
					case ipcpOptDNS1:
						copy(p.reqDNS1[:], o.data)
					case ipcpOptDNS2:
						copy(p.reqDNS2[:], o.data)
					}
				}
			}
			p.ipcpGotAck = true
			return p.maybeIPCPOpened()
		}

	case pppCodeTermReq:
		_ = p.sendPPP(pppProtoIPCP, encodePPPControl(pppCodeTermAck, id, nil))
		return errors.New("ppp: peer sent IPCP Terminate-Request")
	}
	return nil
}

func (p *pppSession) maybeIPCPOpened() error {
	if p.ipcpOpened || !p.ipcpSentAck || !p.ipcpGotAck {
		return nil
	}
	ip := netip.AddrFrom4(p.reqIP)
	if !ip.IsValid() || ip.IsUnspecified() {
		return nil
	}
	p.ipcpOpened = true
	dns1 := netip.AddrFrom4(p.reqDNS1)
	dns2 := netip.AddrFrom4(p.reqDNS2)
	p.onLog("ppp: IPCP opened ip=%s peer=%s dns1=%s dns2=%s", ip, netip.AddrFrom4(p.peerIP), dns1, dns2)
	if p.onIPCPUp != nil {
		p.onIPCPUp(ip, dns1, dns2)
	}
	return nil
}

// --- RFC 2759 MS-CHAPv2 + RFC 3079 MPPE keys ---

var (
	mppeMagic1 = []byte("This is the MPPE Master Key")
	mppeMagic2 = []byte("On the client side, this is the send key; on the server side, it is the receive key.")
	mppeMagic3 = []byte("On the client side, this is the receive key; on the server side, it is the send key.")
	shaPad1    = [40]byte{}
	shaPad2    = func() [40]byte {
		var b [40]byte
		for i := range b {
			b[i] = 0xF2
		}
		return b
	}()
)

func ntPasswordHash(password string) [16]byte {
	u16 := utf16.Encode([]rune(password))
	b := make([]byte, len(u16)*2)
	for i, v := range u16 {
		binary.LittleEndian.PutUint16(b[i*2:], v)
	}
	h := md4.New()
	h.Write(b)
	var out [16]byte
	copy(out[:], h.Sum(nil))
	return out
}

func ntPasswordHashHash(pwHash [16]byte) [16]byte {
	h := md4.New()
	h.Write(pwHash[:])
	var out [16]byte
	copy(out[:], h.Sum(nil))
	return out
}

// desKey56To64 expands 7 bytes (56 bits) to an 8-byte DES key with odd parity per RFC 2759 Section 8.6.
func desKey56To64(in []byte) [8]byte {
	var k [8]byte
	k[0] = in[0] & 0xFE
	k[1] = (in[0] << 7) | (in[1] >> 1)
	k[2] = (in[1] << 6) | (in[2] >> 2)
	k[3] = (in[2] << 5) | (in[3] >> 3)
	k[4] = (in[3] << 4) | (in[4] >> 4)
	k[5] = (in[4] << 3) | (in[5] >> 5)
	k[6] = (in[5] << 2) | (in[6] >> 6)
	k[7] = in[6] << 1
	for i := range k {
		b := k[i] & 0xFE
		ones := 0
		for bit := 1; bit < 8; bit++ {
			if (b>>bit)&1 == 1 {
				ones++
			}
		}
		if ones%2 == 0 {
			b |= 1
		}
		k[i] = b
	}
	return k
}

func challengeResponse(chal [8]byte, pwHash [16]byte) [24]byte {
	var zpw [21]byte
	copy(zpw[:16], pwHash[:])
	var resp [24]byte
	for i := 0; i < 3; i++ {
		dk := desKey56To64(zpw[i*7 : (i+1)*7])
		blk, _ := des.NewCipher(dk[:])
		blk.Encrypt(resp[i*8:(i+1)*8], chal[:])
	}
	return resp
}

func challengeHash(peerChal, authChal [16]byte, username string) [8]byte {
	h := sha1.New()
	h.Write(peerChal[:])
	h.Write(authChal[:])
	h.Write([]byte(username))
	var out [8]byte
	copy(out[:], h.Sum(nil)[:8])
	return out
}

func getMasterKey(pwHashHash [16]byte, ntResp [24]byte) [16]byte {
	h := sha1.New()
	h.Write(pwHashHash[:])
	h.Write(ntResp[:])
	h.Write(mppeMagic1)
	var out [16]byte
	copy(out[:], h.Sum(nil)[:16])
	return out
}

func getAsymmetricStartKey(masterKey [16]byte, magic []byte) [16]byte {
	h := sha1.New()
	h.Write(masterKey[:])
	h.Write(shaPad1[:])
	h.Write(magic)
	h.Write(shaPad2[:])
	var out [16]byte
	copy(out[:], h.Sum(nil)[:16])
	return out
}

func (p *pppSession) handleFrame(proto uint16, payload []byte) (isIPv4 bool, err error) {
	switch proto {
	case pppProtoIPv4:
		return true, nil
	case pppProtoLCP:
		return false, p.handleLCP(payload)
	case pppProtoPAP:
		return false, p.handlePAP(payload)
	case pppProtoCHAP:
		return false, p.handleCHAP(payload)
	case pppProtoIPCP:
		return false, p.handleIPCP(payload)
	case pppProtoCCP, pppProtoIPv6CP:
		return false, p.sendProtoReject(proto, payload)
	default:
		return false, p.sendProtoReject(proto, payload)
	}
}

func mschapv2Compute(authChal, peerChal [16]byte, username, password string) (ntResp [24]byte, hlak [32]byte) {
	ch := challengeHash(peerChal, authChal, username)
	pwHash := ntPasswordHash(password)
	ntResp = challengeResponse(ch, pwHash)
	pwHashHash := ntPasswordHashHash(pwHash)
	masterKey := getMasterKey(pwHashHash, ntResp)
	sendKey := getAsymmetricStartKey(masterKey, mppeMagic2)
	recvKey := getAsymmetricStartKey(masterKey, mppeMagic3)
	copy(hlak[0:16], sendKey[:])
	copy(hlak[16:32], recvKey[:])
	return ntResp, hlak
}
