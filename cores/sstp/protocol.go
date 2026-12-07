package sstp

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha1"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"hash"
	"io"
)

const (
	sstpVersion10 byte = 0x10

	sstpFlagControl byte = 0x01

	// MS-SSTP control message types.
	msgCallConnectRequest uint16 = 0x0001
	msgCallConnectAck     uint16 = 0x0002
	msgCallConnectNack    uint16 = 0x0003
	msgCallConnected      uint16 = 0x0004
	msgCallAbort          uint16 = 0x0005
	msgCallDisconnect     uint16 = 0x0006
	msgCallDisconnectAck  uint16 = 0x0007
	msgEchoRequest        uint16 = 0x0008
	msgEchoResponse       uint16 = 0x0009

	// MS-SSTP attribute IDs.
	attrEncapsulatedProtocolID byte = 0x01
	attrStatusInfo             byte = 0x02
	attrCryptoBinding          byte = 0x03
	attrCryptoBindingReq       byte = 0x04

	encapsulatedProtoPPP uint16 = 0x0001

	hashProtoSHA1   byte = 0x01
	hashProtoSHA256 byte = 0x02

	sstpMaxPacketLen = 4095
)

var cmkSeed = []byte("SSTP inner method derived CMK")

type sstpAttr struct {
	id  byte
	val []byte
}

func randomUUIDv4() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%08X-%04X-%04X-%04X-%012X",
		binary.BigEndian.Uint32(b[0:4]),
		binary.BigEndian.Uint16(b[4:6]),
		binary.BigEndian.Uint16(b[6:8]),
		binary.BigEndian.Uint16(b[8:10]),
		b[10:16],
	)
}

// readPacket reads one SSTP packet (control or data) from r. Payload excludes the 4-byte SSTP header.
func readPacket(r io.Reader) (isControl bool, payload []byte, err error) {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return false, nil, err
	}
	if (hdr[0] & 0xF0) != sstpVersion10 {
		return false, nil, fmt.Errorf("sstp: unexpected version 0x%02x", hdr[0])
	}
	pktLen := int(binary.BigEndian.Uint16(hdr[2:4]) & 0x0FFF)
	if pktLen < 4 {
		return false, nil, fmt.Errorf("sstp: invalid packet length %d", pktLen)
	}
	body := make([]byte, pktLen-4)
	if len(body) > 0 {
		if _, err := io.ReadFull(r, body); err != nil {
			return false, nil, err
		}
	}
	return (hdr[1] & sstpFlagControl) != 0, body, nil
}

func buildPacket(isControl bool, body []byte) ([]byte, error) {
	total := 4 + len(body)
	if total > sstpMaxPacketLen {
		return nil, fmt.Errorf("sstp: packet too large (%d > %d)", total, sstpMaxPacketLen)
	}
	out := make([]byte, total)
	out[0] = sstpVersion10
	if isControl {
		out[1] = sstpFlagControl
	}
	binary.BigEndian.PutUint16(out[2:4], uint16(total))
	copy(out[4:], body)
	return out, nil
}

func buildControlPacket(msgType uint16, attrs []sstpAttr) ([]byte, error) {
	bodyLen := 4
	for _, a := range attrs {
		bodyLen += 4 + len(a.val)
	}
	body := make([]byte, bodyLen)
	binary.BigEndian.PutUint16(body[0:2], msgType)
	binary.BigEndian.PutUint16(body[2:4], uint16(len(attrs)))
	off := 4
	for _, a := range attrs {
		attrLen := 4 + len(a.val)
		body[off] = 0
		body[off+1] = a.id
		binary.BigEndian.PutUint16(body[off+2:off+4], uint16(attrLen))
		copy(body[off+4:], a.val)
		off += attrLen
	}
	return buildPacket(true, body)
}

func buildCallConnectRequest() []byte {
	var proto [2]byte
	binary.BigEndian.PutUint16(proto[:], encapsulatedProtoPPP)
	pkt, _ := buildControlPacket(msgCallConnectRequest, []sstpAttr{
		{id: attrEncapsulatedProtocolID, val: proto[:]},
	})
	return pkt
}

func buildSimpleControl(msgType uint16) []byte {
	pkt, _ := buildControlPacket(msgType, nil)
	return pkt
}

func parseControlPacket(body []byte) (msgType uint16, attrs []sstpAttr, err error) {
	if len(body) < 4 {
		return 0, nil, errors.New("sstp: truncated control header")
	}
	msgType = binary.BigEndian.Uint16(body[0:2])
	numAttrs := int(binary.BigEndian.Uint16(body[2:4]))
	off := 4
	attrs = make([]sstpAttr, 0, numAttrs)
	for i := 0; i < numAttrs; i++ {
		if off+4 > len(body) {
			return 0, nil, errors.New("sstp: truncated attribute header")
		}
		id := body[off+1]
		attrLen := int(binary.BigEndian.Uint16(body[off+2:off+4]) & 0x0FFF)
		if attrLen < 4 || off+attrLen > len(body) {
			return 0, nil, fmt.Errorf("sstp: bad attribute length %d", attrLen)
		}
		val := make([]byte, attrLen-4)
		copy(val, body[off+4:off+attrLen])
		attrs = append(attrs, sstpAttr{id: id, val: val})
		off += attrLen
	}
	return msgType, attrs, nil
}

func parseCryptoBindingReq(val []byte) (hashBitmask byte, nonce [32]byte, err error) {
	if len(val) < 36 {
		return 0, nonce, fmt.Errorf("sstp: short crypto binding req (%d)", len(val))
	}
	hashBitmask = val[3]
	copy(nonce[:], val[4:36])
	return hashBitmask, nonce, nil
}

// buildCallConnected builds SSTP_MSG_CALL_CONNECTED (112 bytes) with Crypto Binding MAC per MS-SSTP 3.2.5.
func buildCallConnected(hashBitmask byte, nonce [32]byte, certSHA256 [32]byte, certSHA1 [20]byte, hlak [32]byte) []byte {
	selectedHash := hashProtoSHA256
	var hashNew func() hash.Hash = sha256.New
	cmkLen := 32
	var certHash [32]byte
	if hashBitmask&hashProtoSHA256 != 0 {
		selectedHash = hashProtoSHA256
		hashNew = sha256.New
		cmkLen = 32
		certHash = certSHA256
	} else {
		selectedHash = hashProtoSHA1
		hashNew = sha1.New
		cmkLen = 20
		copy(certHash[:], certSHA1[:])
	}

	// CMK = first cmkLen octets of PRF+(HLAK, "SSTP inner method derived CMK" || uint16le(cmkLen) || 0x01)
	cmkInput := make([]byte, 0, len(cmkSeed)+3)
	cmkInput = append(cmkInput, cmkSeed...)
	cmkInput = append(cmkInput, byte(cmkLen), 0x00, 0x01)
	mac1 := hmac.New(hashNew, hlak[:])
	mac1.Write(cmkInput)
	cmk := mac1.Sum(nil)[:cmkLen]

	attrVal := make([]byte, 100)
	attrVal[3] = selectedHash
	copy(attrVal[4:36], nonce[:])
	copy(attrVal[36:68], certHash[:])
	// attrVal[68:100] is CompoundMAC, zeroed while hashing the full Call Connected packet.

	pkt, _ := buildControlPacket(msgCallConnected, []sstpAttr{
		{id: attrCryptoBinding, val: attrVal},
	})

	mac2 := hmac.New(hashNew, cmk)
	mac2.Write(pkt)
	compoundMAC := mac2.Sum(nil)
	// Offset inside 112-byte pkt: 4 (SSTP) + 4 (Ctrl) + 4 (AttrHdr) + 4 (Resv+Hash) + 32 (Nonce) + 32 (CertHash) = 80.
	copy(pkt[80:112], compoundMAC)
	return pkt
}
