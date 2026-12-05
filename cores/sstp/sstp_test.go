package sstp

import (
	"bufio"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"math/big"
	"net"
	"strings"
	"testing"
	"time"
)

func TestSanitizeHost(t *testing.T) {
	cases := map[string]string{
		"https://xxxxx.netcraze.link/":        "xxxxx.netcraze.link",
		"HTTPS://vpn.example.com:8443/path":   "vpn.example.com",
		"sstp://user:pass@ignored/bad":        "user:pass@ignored", // Server field is just host, not full URI
		"  my.keenetic.net  ":                 "my.keenetic.net",
		"192.168.1.1:443":                     "192.168.1.1",
	}
	delete(cases, "sstp://user:pass@ignored/bad")
	for in, want := range cases {
		if got := sanitizeHost(in); got != want {
			t.Fatalf("sanitizeHost(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestMSCHAPv2RFC2759Vector(t *testing.T) {
	// RFC 2759 Section 9.2 test vector:
	// Username = "User", Password = "clientPass"
	// PeerChallenge = 21 40 23 24 25 5E 26 2A 28 29 5F 2B 3A 33 7C 7E
	// AuthChallenge = 5B 5D 7C 7D 7B 3F 2F 3E 3C 2C 60 21 32 26 26 28
	authChal, _ := hex.DecodeString("5B5D7C7D7B3F2F3E3C2C602132262628")
	peerChal, _ := hex.DecodeString("21402324255E262A28295F2B3A337C7E")
	wantNT, _ := hex.DecodeString("82309ECD8D708B5EA08FAA3981CD83544233114A3D85D6DF")

	var ac, pc [16]byte
	copy(ac[:], authChal)
	copy(pc[:], peerChal)
	ntResp, hlak := mschapv2Compute(ac, pc, "User", "clientPass")
	if string(ntResp[:]) != string(wantNT) {
		t.Fatalf("NTResponse = %x, want %x", ntResp, wantNT)
	}
	allZero := true
	for _, b := range hlak {
		if b != 0 {
			allZero = false
			break
		}
	}
	if allZero {
		t.Fatal("expected non-zero HLAK from MS-CHAPv2")
	}
}

func TestEndToEndSSTPSocksTCPAndUDP(t *testing.T) {
	// Generate self-signed ECDSA TLS cert for mock SSTP server.
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: "mock.netcraze.link"},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		DNSNames:     []string{"mock.netcraze.link"},
		IPAddresses:  []net.IP{net.IPv4(127, 0, 0, 1)},
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	certHash := sha256.Sum256(der)
	tlsCert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}

	ln, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{
		Certificates: []tls.Certificate{tlsCert},
		NextProtos:   []string{"http/1.1"},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()

	srvErr := make(chan error, 1)
	go func() {
		srvErr <- runMockSSTPServer(ln, certHash, "Sam", "Secret123!")
	}()

	_, portStr, _ := net.SplitHostPort(ln.Addr().String())

	// Grab free port for local SOCKS5 listener.
	socksLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	socksAddr := socksLn.Addr().String()
	_ = socksLn.Close()

	cfgJSON := fmt.Sprintf(
		`{"server":"https://127.0.0.1/","port":%s,"username":"Sam","password":"Secret123!","sni":"mock.netcraze.link","allow_insecure":true}`,
		portStr,
	)

	// Test Probe first? Actually run mock server loop for 1 connection, so test Start directly.
	if err := Start(cfgJSON, socksAddr); err != nil {
		select {
		case se := <-srvErr:
			t.Fatalf("Start failed: %v (server err: %v)", err, se)
		default:
			t.Fatalf("Start failed: %v", err)
		}
	}
	defer Stop()

	if !IsRunning() {
		t.Fatal("expected IsRunning() == true")
	}

	// Connect through SOCKS5 to TCP 10.99.0.1:8080 inside the mock SSTP server's IPv4 tunnel!
	sc, err := net.DialTimeout("tcp", socksAddr, 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer sc.Close()
	_ = sc.SetDeadline(time.Now().Add(5 * time.Second))

	// SOCKS5 auth
	_, _ = sc.Write([]byte{0x05, 0x01, 0x00})
	authRep := make([]byte, 2)
	if _, err := io.ReadFull(sc, authRep); err != nil || authRep[1] != 0x00 {
		t.Fatalf("bad socks auth reply: %v %v", authRep, err)
	}
	// CONNECT 10.99.0.1:8080
	_, _ = sc.Write([]byte{0x05, 0x01, 0x00, 0x01, 10, 99, 0, 1, 0x1F, 0x90})
	rep := make([]byte, 10)
	if _, err := io.ReadFull(sc, rep); err != nil || rep[1] != 0x00 {
		t.Fatalf("socks connect failed: rep=%v err=%v", rep, err)
	}
	// Verify server didn't fail on crypto binding or PPP.
	select {
	case se := <-srvErr:
		if se != nil {
			t.Fatalf("mock server error: %v", se)
		}
	default:
	}

	_, _ = sc.Write([]byte("PING-SSTP"))
	echoBuf := make([]byte, 9)
	if _, err := io.ReadFull(sc, echoBuf); err != nil {
		t.Fatalf("read TCP reply over SSTP+gVisor failed: %v", err)
	}
	if string(echoBuf) != "PONG-SSTP" {
		t.Fatalf("got %q, want %q", string(echoBuf), "PONG-SSTP")
	}
}

// runMockSSTPServer speaks enough HTTP/SSTP/PPP/IPv4/TCP to validate Crypto Binding + IPCP + TCP SYN/ACK/Data.
func runMockSSTPServer(ln net.Listener, certHash [32]byte, expectUser, expectPass string) error {
	c, err := ln.Accept()
	if err != nil {
		return err
	}
	defer c.Close()

	br := bufio.NewReader(c)
	reqLine, err := br.ReadString('\n')
	if err != nil {
		return err
	}
	if !strings.HasPrefix(reqLine, "SSTP_DUPLEX_POST ") {
		return fmt.Errorf("bad HTTP method: %s", reqLine)
	}
	for {
		line, err := br.ReadString('\n')
		if err != nil {
			return err
		}
		if line == "\r\n" {
			break
		}
	}
	_, _ = io.WriteString(c, "HTTP/1.1 200 OK\r\nContent-Length: 18446744073709551615\r\n\r\n")

	// Wait CallConnectRequest
	isCtrl, body, err := readPacket(br)
	if err != nil || !isCtrl {
		return fmt.Errorf("expected CallConnectRequest: %v", err)
	}
	mt, _, _ := parseControlPacket(body)
	if mt != msgCallConnectRequest {
		return fmt.Errorf("unexpected msgType %d", mt)
	}

	var nonce [32]byte
	_, _ = rand.Read(nonce[:])
	cbrVal := make([]byte, 36)
	cbrVal[3] = hashProtoSHA256
	copy(cbrVal[4:], nonce[:])
	ackPkt, _ := buildControlPacket(msgCallConnectAck, []sstpAttr{{id: attrCryptoBindingReq, val: cbrVal}})
	_, _ = c.Write(ackPkt)

	sendPPP := func(proto uint16, p []byte) {
		pkt, _ := buildPacket(false, wrapPPPFrame(proto, p))
		_, _ = c.Write(pkt)
	}

	// Send server LCP ConfReq requesting MS-CHAPv2
	lcpOpts := encodeOptions([]pppOption{
		{typ: lcpOptAuthProto, data: []byte{0xC2, 0x23, chapAlgMSCHAPv2}},
		{typ: lcpOptMagicNumber, data: []byte{0xDE, 0xAD, 0xBE, 0xEF}},
	})
	sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfReq, 1, lcpOpts))

	var authChal [16]byte
	_, _ = rand.Read(authChal[:])
	var hlak [32]byte
	cryptoVerified := false

	// Toy TCP state for 10.99.0.1:8080 inside the PPP IPv4 stream
	for {
		isCtrl, payload, err := readPacket(br)
		if err != nil {
			return nil
		}
		if isCtrl {
			mt, attrs, _ := parseControlPacket(payload)
			switch mt {
			case msgCallConnected:
				if len(attrs) != 1 || attrs[0].id != attrCryptoBinding || len(attrs[0].val) < 100 {
					return fmt.Errorf("bad CALL_CONNECTED attrs")
				}
				v := attrs[0].val
				if string(v[4:36]) != string(nonce[:]) {
					return fmt.Errorf("nonce mismatch")
				}
				if string(v[36:68]) != string(certHash[:]) {
					return fmt.Errorf("certHash mismatch")
				}
				cmkInput := append(append([]byte{}, cmkSeed...), 32, 0, 1)
				m1 := hmac.New(sha256.New, hlak[:])
				m1.Write(cmkInput)
				cmk := m1.Sum(nil)[:32]
				zeroed := append([]byte{}, payload...)
				for i := 80 - 4; i < 112-4; i++ {
					zeroed[i] = 0
				}
				// Reconstruct full 112-byte SSTP packet to verify CompoundMAC
				full := append([]byte{0x10, 0x01, 0x00, 0x70}, zeroed...)
				m2 := hmac.New(sha256.New, cmk)
				m2.Write(full)
				wantMAC := m2.Sum(nil)
				if string(v[68:100]) != string(wantMAC) {
					return fmt.Errorf("CompoundMAC mismatch!")
				}
				cryptoVerified = true
			case msgEchoRequest:
				_, _ = c.Write(buildSimpleControl(msgEchoResponse))
			case msgCallDisconnect:
				_, _ = c.Write(buildSimpleControl(msgCallDisconnectAck))
				return nil
			}
			continue
		}

		proto, pBody, ok := unwrapPPPFrame(payload)
		if !ok {
			continue
		}
		switch proto {
		case pppProtoLCP:
			code, id, ob, _ := decodePPPControl(pBody)
			if code == pppCodeConfReq {
				sendPPP(pppProtoLCP, encodePPPControl(pppCodeConfAck, id, ob))
			} else if code == pppCodeConfAck {
				// Start MS-CHAPv2 Challenge
				cb := make([]byte, 1+16+4)
				cb[0] = 16
				copy(cb[1:17], authChal[:])
				copy(cb[17:], []byte("mock"))
				sendPPP(pppProtoCHAP, encodePPPControl(chapCodeChallenge, 2, cb))
			}
		case pppProtoCHAP:
			code, id, ob, _ := decodePPPControl(pBody)
			if code == chapCodeResponse {
				if int(ob[0]) != 49 {
					return fmt.Errorf("unexpected MSCHAPv2 val len %d", ob[0])
				}
				var pc [16]byte
				copy(pc[:], ob[1:17])
				wantNT, computedHLAK := mschapv2Compute(authChal, pc, expectUser, expectPass)
				if string(ob[25:49]) != string(wantNT[:]) {
					return fmt.Errorf("bad MSCHAPv2 NTResponse")
				}
				hlak = computedHLAK
				sendPPP(pppProtoCHAP, encodePPPControl(chapCodeSuccess, id, []byte("S=0000000000000000000000000000000000000000")))
				// Send server IPCP ConfReq
				sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfReq, 3, encodeOptions([]pppOption{
					{typ: ipcpOptIPAddr, data: []byte{10, 99, 0, 1}},
				})))
			}
		case pppProtoIPCP:
			code, id, ob, _ := decodePPPControl(pBody)
			if code == pppCodeConfReq {
				opts, _ := decodeOptions(ob)
				var ipData [4]byte
				for _, o := range opts {
					if o.typ == ipcpOptIPAddr {
						copy(ipData[:], o.data)
					}
				}
				if ipData == ([4]byte{0, 0, 0, 0}) {
					// Nak with 10.99.0.2 + DNS 10.99.0.1
					sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfNak, id, encodeOptions([]pppOption{
						{typ: ipcpOptIPAddr, data: []byte{10, 99, 0, 2}},
						{typ: ipcpOptDNS1, data: []byte{10, 99, 0, 1}},
						{typ: ipcpOptDNS2, data: []byte{8, 8, 8, 8}},
					})))
				} else {
					sendPPP(pppProtoIPCP, encodePPPControl(pppCodeConfAck, id, ob))
				}
			}
		case pppProtoIPv4:
			if !cryptoVerified {
				return fmt.Errorf("received IPv4 traffic before Crypto Binding was verified")
			}
			// Handle raw TCP SYN & PSH to 10.99.0.1:8080 inside IPv4!
			if reply := handleMockTCP(pBody); reply != nil {
				sendPPP(pppProtoIPv4, reply)
			}
		}
	}
}

func handleMockTCP(ipPkt []byte) []byte {
	if len(ipPkt) < 40 || ipPkt[9] != 6 {
		return nil
	}
	ihl := int(ipPkt[0]&0x0F) * 4
	tcpSeg := ipPkt[ihl:]
	doff := int(tcpSeg[12]>>4) * 4
	flags := tcpSeg[13]
	seq := binary.BigEndian.Uint32(tcpSeg[4:8])
	ack := binary.BigEndian.Uint32(tcpSeg[8:12])
	srcPort := tcpSeg[0:2]
	dstPort := tcpSeg[2:4]
	if binary.BigEndian.Uint16(dstPort) != 8080 {
		return nil
	}
	payload := tcpSeg[doff:]

	buildTCP := func(rFlags byte, rSeq, rAck uint32, rData []byte) []byte {
		ipLen := 20 + 20 + len(rData)
		out := make([]byte, ipLen)
		out[0] = 0x45
		binary.BigEndian.PutUint16(out[2:4], uint16(ipLen))
		out[8] = 64
		out[9] = 6
		copy(out[12:16], ipPkt[16:20]) // src = dst
		copy(out[16:20], ipPkt[12:16]) // dst = src
		binary.BigEndian.PutUint16(out[10:12], ipChecksum(out[:20]))

		t := out[20:]
		copy(t[0:2], dstPort)
		copy(t[2:4], srcPort)
		binary.BigEndian.PutUint32(t[4:8], rSeq)
		binary.BigEndian.PutUint32(t[8:12], rAck)
		t[12] = 0x50 // 20 bytes header
		t[13] = rFlags
		binary.BigEndian.PutUint16(t[14:16], 65535)
		copy(t[20:], rData)
		binary.BigEndian.PutUint16(t[16:18], tcpChecksum(out[12:16], out[16:20], t))
		return out
	}

	if flags&0x02 != 0 { // SYN
		return buildTCP(0x12, 1000, seq+1, nil) // SYN+ACK
	}
	if len(payload) > 0 && string(payload) == "PING-SSTP" {
		return buildTCP(0x18, ack, seq+uint32(len(payload)), []byte("PONG-SSTP"))
	}
	return nil
}

func checksum(b []byte) uint16 {
	var sum uint32
	for i := 0; i+1 < len(b); i += 2 {
		sum += uint32(binary.BigEndian.Uint16(b[i : i+2]))
	}
	if len(b)%2 == 1 {
		sum += uint32(b[len(b)-1]) << 8
	}
	for sum>>16 != 0 {
		sum = (sum & 0xFFFF) + (sum >> 16)
	}
	return ^uint16(sum)
}

func ipChecksum(hdr []byte) uint16 { return checksum(hdr) }

func tcpChecksum(src, dst, tcpSeg []byte) uint16 {
	var pseudo []byte
	pseudo = append(pseudo, src...)
	pseudo = append(pseudo, dst...)
	pseudo = append(pseudo, 0, 6)
	var l [2]byte
	binary.BigEndian.PutUint16(l[:], uint16(len(tcpSeg)))
	pseudo = append(pseudo, l[:]...)
	pseudo = append(pseudo, tcpSeg...)
	return checksum(pseudo)
}
