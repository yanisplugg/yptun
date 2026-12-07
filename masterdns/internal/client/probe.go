package client

import (
	"encoding/binary"
	"fmt"

	DnsParser "masterdnsvpn-go/internal/dnsparser"
	Enums "masterdnsvpn-go/internal/enums"
)

// TunnelProbe is a single encoded DNS query that only the configured MasterDNS server can answer,
// along with a checker verifying the decrypted server response.
type TunnelProbe struct {
	Name  string
	Query []byte
	Check func(response []byte) error
}

// TunnelProbes builds upload and download MTU test queries for the configured minimum MTU so an
// external resolver pool (SmartPool) can verify that a candidate resolver forwards TXT queries to
// the MasterDNS server and returns uncorrupted responses.
func (c *Client) TunnelProbes() ([]TunnelProbe, error) {
	if c == nil || c.codec == nil {
		return nil, fmt.Errorf("client not initialized")
	}
	if len(c.cfg.Domains) == 0 {
		return nil, fmt.Errorf("no tunnel domain configured")
	}
	domain := c.cfg.Domains[0]

	minUpload := max(minUploadMTUFloor, max(1+mtuProbeCodeLength, c.cfg.MinUploadMTU))
	upPayload, upCode, upBase64, err := c.buildMTUProbePayload(minUpload)
	if err != nil {
		return nil, fmt.Errorf("build upload probe payload: %w", err)
	}
	upQuery, err := c.buildMTUProbeQuery(domain, Enums.PACKET_MTU_UP_REQ, upPayload)
	if err != nil {
		return nil, fmt.Errorf("build upload probe query: %w", err)
	}

	minDown := max(minDownloadMTUFloor, c.cfg.MinDownloadMTU)
	targetDown := max(minDown, 350)
	if c.cfg.MaxDownloadMTU > 0 && targetDown > c.cfg.MaxDownloadMTU {
		targetDown = max(minDown, c.cfg.MaxDownloadMTU)
	}
	effDown := effectiveDownloadMTUProbeSize(targetDown)
	downReqLen := max(1+mtuProbeCodeLength+2, minUpload)
	downPayload, downCode, downBase64, err := c.buildMTUProbePayload(downReqLen)
	if err != nil {
		return nil, fmt.Errorf("build download probe payload: %w", err)
	}
	binary.BigEndian.PutUint16(downPayload[1+mtuProbeCodeLength:1+mtuProbeCodeLength+2], uint16(effDown))
	downQuery, err := c.buildMTUProbeQuery(domain, Enums.PACKET_MTU_DOWN_REQ, downPayload)
	if err != nil {
		return nil, fmt.Errorf("build download probe query: %w", err)
	}

	return []TunnelProbe{
		{
			Name:  "upload",
			Query: upQuery,
			Check: func(response []byte) error {
				pkt, err := DnsParser.ExtractVPNResponse(response, upBase64)
				if err != nil {
					return fmt.Errorf("upload extract: %w", err)
				}
				if pkt.PacketType != Enums.PACKET_MTU_UP_RES {
					return fmt.Errorf("upload unexpected packet type %d", pkt.PacketType)
				}
				if len(pkt.Payload) != 6 {
					return fmt.Errorf("upload bad payload length %d", len(pkt.Payload))
				}
				if binary.BigEndian.Uint32(pkt.Payload[:mtuProbeCodeLength]) != upCode {
					return fmt.Errorf("upload probe code mismatch")
				}
				if int(binary.BigEndian.Uint16(pkt.Payload[mtuProbeCodeLength:mtuProbeCodeLength+2])) != minUpload {
					return fmt.Errorf("upload mtu mismatch")
				}
				return nil
			},
		},
		{
			Name:  "download",
			Query: downQuery,
			Check: func(response []byte) error {
				pkt, err := DnsParser.ExtractVPNResponse(response, downBase64)
				if err != nil {
					return fmt.Errorf("download extract: %w", err)
				}
				if pkt.PacketType != Enums.PACKET_MTU_DOWN_RES {
					return fmt.Errorf("download unexpected packet type %d", pkt.PacketType)
				}
				if len(pkt.Payload) != effDown || len(pkt.Payload) < 1+mtuProbeCodeLength+1 {
					return fmt.Errorf("download bad payload length %d (want %d)", len(pkt.Payload), effDown)
				}
				if binary.BigEndian.Uint32(pkt.Payload[:mtuProbeCodeLength]) != downCode {
					return fmt.Errorf("download probe code mismatch")
				}
				if int(binary.BigEndian.Uint16(pkt.Payload[mtuProbeCodeLength:mtuProbeCodeLength+2])) != effDown {
					return fmt.Errorf("download mtu mismatch")
				}
				return nil
			},
		},
	}, nil
}
