// Package mdnsmobile is the olcvpn-client wrapper around the MasterDnsVPN client. It is the single
// entry point for BOTH platforms: gomobile binds it into the Android cores AAR, and the desktop
// yptuncore links it through cgo, exactly as the dnstt wrapper it replaces did.
//
// The upstream client is a CLI that reads a TOML/JSON config plus a resolver list from disk, and its
// config loader always reads the resolver file, so this wrapper materialises both files in a caller-
// supplied work directory and then drives the library API (client.Bootstrap → Run → cancel).
//
// gomobile can only bind basic types, so lists arrive as comma/newline separated strings and the
// socket protector arrives as an interface rather than a bare func.
package mdnsmobile

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	mDNS "github.com/miekg/dns"

	"masterdnsvpn-go/internal/client"
	"masterdnsvpn-go/internal/config"
	"masterdnsvpn-go/internal/dnspool"
	"masterdnsvpn-go/internal/logger"
	"masterdnsvpn-go/internal/netutil"
	"masterdnsvpn-go/internal/version"
)

// Encryption methods, mirroring DATA_ENCRYPTION_METHOD in the upstream config. They must match the
// server. XOR is the light one; the AEAD modes cost more but are real encryption.
const (
	EncryptionNone      = 0
	EncryptionXOR       = 1
	EncryptionChaCha20  = 2
	EncryptionAES128GCM = 3
	EncryptionAES192GCM = 4
	EncryptionAES256GCM = 5
)

const (
	defaultPoolWant        = 10
	defaultPoolConcurrency = 150
	defaultPoolDuplicate   = 1
	defaultPreTestDomain   = "www.google.com"
	defaultPreTestRecord   = "a"
	smartPoolConfigFile    = "smart_pool.json"
	smartPoolHistoryFile   = "smart_pool_history.json"
)

// SmartPoolConfig optionally lives in <workDir>/smart_pool.json so Android/Desktop/iOS hosts can
// tune Smart Pool without breaking existing gomobile/C signatures.
type SmartPoolConfig struct {
	Enabled            *bool  `json:"enabled,omitempty"`
	LoadBalance        string `json:"load_balance,omitempty"`
	Want               int    `json:"want,omitempty"`
	Country            string `json:"country,omitempty"`
	PreTestDomain      string `json:"pretest_domain,omitempty"`
	PreTestRecord      string `json:"pretest_record,omitempty"`
	Duplicate          int    `json:"duplicate,omitempty"`
	FailFast           *bool  `json:"fail_fast,omitempty"`
	DownloadPollWindow int    `json:"download_poll_window,omitempty"`
}

// SocketProtector lets the host (Android VpnService) exclude the tunnel's DNS sockets from the VPN
// routes, so queries egress over the real network instead of looping into the tunnel that carries
// them. gomobile cannot bind a bare func parameter, so the callback is exposed as an interface.
type SocketProtector interface {
	Protect(fd int) bool
}

// SetBindInterface pins outbound MasterDNS / SmartPool sockets on desktop to a physical network
// interface index (0 disables pinning).
func SetBindInterface(index int) {
	if index < 0 {
		index = 0
	}
	netutil.SetBindInterface(uint32(index))
}

// Version reports the vendored MasterDnsVPN version.
func Version() string { return version.GetVersion() }

// MasterDnsClient is one running DNS tunnel: a local SOCKS5 listener whose traffic is carried inside
// DNS queries to the MasterDnsVPN server.
type MasterDnsClient struct {
	mu sync.Mutex

	workDir      string
	configPath   string
	resolverPath string

	domains          []string
	resolvers        []string
	encryptionKey    string
	encryptionMethod int
	listenHost       string
	listenPort       int
	socksUser        string
	socksPass        string

	// Tuning that the UI exposes; zero means "leave the upstream default alone".
	balancingStrategy   int
	packetDuplication   int
	uploadCompression   int
	downloadCompression int
	logLevel            string

	smartPoolOverride *SmartPoolConfig

	protector SocketProtector

	app     *client.Client
	pool    *dnspool.Pool
	cancel  context.CancelFunc
	done    chan struct{}
	running bool
	runErr  error

	probeTotal    atomic.Int64
	probeDnsOk    atomic.Int64
	probeTunnelOk atomic.Int64
	lastProbeErr  atomic.Value
}

// NewClient prepares a tunnel client.
//
//   - workDir is a writable directory owned by the caller: the generated config and resolver list
//     live there (Android: the app's files dir; desktop: %APPDATA%\YPtun).
//   - domains is the delegated tunnel domain(s), comma or newline separated — they must match the
//     server's DOMAIN.
//   - resolvers is the DNS resolver list, comma or newline separated, each "ip", "ip:port",
//     CIDR range, "dot://host:853", "https://host/dns-query", "tcp://host:53", or "auto".
//   - encryptionMethod is one of the Encryption* constants and must match the server.
//   - listenAddr is the local SOCKS5 listener, "host:port".
//   - socksUser/socksPass enable username/password auth on that listener; both blank = no auth.
func NewClient(
	workDir string,
	domains string,
	encryptionKey string,
	encryptionMethod int,
	resolvers string,
	listenAddr string,
	socksUser string,
	socksPass string,
) (*MasterDnsClient, error) {
	domainList := splitList(domains)
	if len(domainList) == 0 {
		return nil, fmt.Errorf("masterdns: no tunnel domain")
	}
	resolverList := splitList(resolvers)
	if len(resolverList) == 0 {
		return nil, fmt.Errorf("masterdns: no DNS resolvers")
	}
	if strings.TrimSpace(encryptionKey) == "" {
		return nil, fmt.Errorf("masterdns: encryption key is required")
	}
	if encryptionMethod < EncryptionNone || encryptionMethod > EncryptionAES256GCM {
		return nil, fmt.Errorf("masterdns: unsupported encryption method %d", encryptionMethod)
	}

	host, portText, err := net.SplitHostPort(strings.TrimSpace(listenAddr))
	if err != nil {
		return nil, fmt.Errorf("masterdns: bad listen address %q: %w", listenAddr, err)
	}
	port, err := strconv.Atoi(portText)
	if err != nil || port <= 0 || port > 65535 {
		return nil, fmt.Errorf("masterdns: bad listen port %q", portText)
	}

	workDir = strings.TrimSpace(workDir)
	if workDir == "" {
		return nil, fmt.Errorf("masterdns: work directory is required")
	}

	return &MasterDnsClient{
		workDir:          workDir,
		domains:          domainList,
		resolvers:        resolverList,
		encryptionKey:    strings.TrimSpace(encryptionKey),
		encryptionMethod: encryptionMethod,
		listenHost:       host,
		listenPort:       port,
		socksUser:        socksUser,
		socksPass:        socksPass,
		logLevel:         "INFO",
	}, nil
}

// SetProtectSocket installs the Android socket protector. Must be called before Start().
func (c *MasterDnsClient) SetProtectSocket(protector SocketProtector) {
	if c == nil {
		return
	}
	c.mu.Lock()
	c.protector = protector
	c.mu.Unlock()
}

// SetResolverBalancingStrategy sets RESOLVER_BALANCING_STRATEGY (1..8); 0 keeps the upstream default.
func (c *MasterDnsClient) SetResolverBalancingStrategy(strategy int) {
	if c == nil || strategy < 0 || strategy > 8 {
		return
	}
	c.mu.Lock()
	c.balancingStrategy = strategy
	c.mu.Unlock()
}

// SetPacketDuplication sets PACKET_DUPLICATION_COUNT (and SETUP_PACKET_DUPLICATION_COUNT); 0 keeps default.
// In SmartPool mode, the count applies to separate submissions of download ACKs.
func (c *MasterDnsClient) SetPacketDuplication(count int) {
	if c == nil || count < 0 || count > 10 {
		return
	}
	c.mu.Lock()
	c.packetDuplication = count
	c.mu.Unlock()
}

// SetCompression sets UPLOAD_COMPRESSION_TYPE and DOWNLOAD_COMPRESSION_TYPE (0=off, 1=zstd, 2=lz4, 3=zlib).
func (c *MasterDnsClient) SetCompression(upload, download int) {
	if c == nil {
		return
	}
	c.mu.Lock()
	if upload >= 0 && upload <= 3 {
		c.uploadCompression = upload
	}
	if download >= 0 && download <= 3 {
		c.downloadCompression = download
	}
	c.mu.Unlock()
}

// SetLogLevel sets the client log level (DEBUG/INFO/WARN/ERROR).
func (c *MasterDnsClient) SetLogLevel(level string) {
	if c == nil {
		return
	}
	level = strings.ToUpper(strings.TrimSpace(level))
	if level == "" {
		return
	}
	c.mu.Lock()
	c.logLevel = level
	c.mu.Unlock()
}

// SetSmartPool configures Smart Pool directly using gomobile-friendly primitive parameters.
func (c *MasterDnsClient) SetSmartPool(enabled bool, loadBalance string, want int, country string) {
	if c == nil {
		return
	}
	c.mu.Lock()
	en := enabled
	c.smartPoolOverride = &SmartPoolConfig{
		Enabled:     &en,
		LoadBalance: strings.TrimSpace(loadBalance),
		Want:        want,
		Country:     strings.TrimSpace(country),
	}
	c.mu.Unlock()
}

// SmartPoolSummary returns a human-readable summary of active Smart Pool resolvers and probe
// counters, or "" if Smart Pool was not started.
func (c *MasterDnsClient) SmartPoolSummary() string {
	if c == nil {
		return ""
	}
	c.mu.Lock()
	pool := c.pool
	c.mu.Unlock()
	if pool == nil {
		return ""
	}
	total, working, healthy := pool.StatsSummary()
	checked := c.probeTotal.Load()
	dnsOk := c.probeDnsOk.Load()
	tunnelOk := c.probeTunnelOk.Load()
	lastErr, _ := c.lastProbeErr.Load().(string)
	if working == 0 && checked > 0 {
		if lastErr != "" {
			return fmt.Sprintf("probed=%d dns_ok=%d tunnel_ok=%d (last: %s)", checked, dnsOk, tunnelOk, lastErr)
		}
		return fmt.Sprintf("probed=%d dns_ok=%d tunnel_ok=%d", checked, dnsOk, tunnelOk)
	}
	return fmt.Sprintf("%d/%d working (%d healthy, probed=%d dns_ok=%d tunnel_ok=%d)", working, total, healthy, checked, dnsOk, tunnelOk)
}

// ListenAddress is the local SOCKS5 endpoint the tunnel serves.
func (c *MasterDnsClient) ListenAddress() string {
	if c == nil {
		return ""
	}
	return net.JoinHostPort(c.listenHost, strconv.Itoa(c.listenPort))
}

type smartPoolLogger struct {
	log *logger.Logger
}

func (l smartPoolLogger) Debugf(format string, args ...any) {
	if l.log != nil {
		l.log.Debugf(format, args...)
	}
}
func (l smartPoolLogger) Infof(format string, args ...any) {
	if l.log != nil {
		l.log.Infof(format, args...)
	}
}
func (l smartPoolLogger) Warnf(format string, args ...any) {
	if l.log != nil {
		l.log.Warnf(format, args...)
	}
}
func (l smartPoolLogger) Errorf(format string, args ...any) {
	if l.log != nil {
		l.log.Errorf(format, args...)
	}
}

// Start writes the config files and brings the tunnel up in the background. When Smart Pool is
// enabled (explicitly via smart_pool.json / SetSmartPool or implicitly when resolvers contain
// "auto", dot://, https://, tcp://), it launches a local resolver pool that probes candidates
// against both plain DNS and real MasterDNS tunnel queries before starting the tunnel.
func (c *MasterDnsClient) Start() error {
	if c == nil {
		return fmt.Errorf("masterdns: nil client")
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.running {
		return fmt.Errorf("masterdns: already running")
	}

	if c.protector != nil {
		protector := c.protector
		netutil.SetProtectFD(func(fd int) bool { return protector.Protect(fd) })
	} else {
		netutil.SetProtectFD(nil)
	}

	spCfg := c.resolveSmartPoolConfig()
	smartPoolActive := (spCfg.Enabled != nil && *spCfg.Enabled) || dnspool.NeedsSmartPool(c.resolvers)

	var (
		poolCopies int
		pool       *dnspool.Pool
		candidates []dnspool.Candidate
		effective  = c.resolvers
	)
	if smartPoolActive {
		want := spCfg.Want
		if want <= 0 {
			want = defaultPoolWant
		}
		candidates = dnspool.ExpandWith(c.resolvers, dnspool.DiscoveryOptions{
			Country: spCfg.Country,
			Want:    want,
		})
		for _, cand := range candidates {
			if cand.Auto {
				continue
			}
			if err := dnspool.ValidateResolver(cand.Address); err != nil {
				netutil.SetProtectFD(nil)
				return fmt.Errorf("masterdns: invalid resolver %q: %w", cand.Address, err)
			}
		}

		dup := spCfg.Duplicate
		if dup <= 0 {
			dup = c.packetDuplication
		}
		if dup <= 0 {
			dup = defaultPoolDuplicate
		}
		poolCopies = dup
		failFast := true
		if spCfg.FailFast != nil {
			failFast = *spCfg.FailFast
		}

		poolLog := smartPoolLogger{log: logger.New("MasterDnsVPN SmartPool", c.logLevel)}
		var err error
		pool, err = dnspool.StartPool(poolLog, dnspool.PoolOptions{
			LoadBalance: spCfg.LoadBalance,
			// Pool fan-out only returns one answer. The client submits ACK copies separately.
			Duplicate: 1,
			FailFast:  failFast,
		}, dnspool.ProtectedDialFunc())
		if err != nil {
			netutil.SetProtectFD(nil)
			return err
		}
		effective = []string{pool.Addr()}
	}

	if err := c.writeConfigFilesForResolvers(effective, smartPoolActive, spCfg.DownloadPollWindow); err != nil {
		if pool != nil {
			_ = pool.Close()
		}
		netutil.SetProtectFD(nil)
		return err
	}

	app, err := client.Bootstrap(c.configPath, "", config.ClientConfigOverrides{})
	if err != nil {
		if pool != nil {
			_ = pool.Close()
		}
		netutil.SetProtectFD(nil)
		return fmt.Errorf("masterdns: %w", err)
	}
	app.SetSmartPoolCopies(poolCopies)

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	c.app = app
	c.pool = pool
	c.cancel = cancel
	c.done = done
	c.running = true
	c.runErr = nil
	c.probeTotal.Store(0)
	c.probeDnsOk.Store(0)
	c.probeTunnelOk.Store(0)
	c.lastProbeErr.Store("")

	if pool == nil {
		go func() {
			err := app.Run(ctx)
			c.mu.Lock()
			c.running = false
			c.runErr = err
			c.mu.Unlock()
			close(done)
		}()
		return nil
	}

	preTestDomain := strings.TrimSpace(spCfg.PreTestDomain)
	if preTestDomain == "" {
		preTestDomain = defaultPreTestDomain
	}
	preTestRecord := strings.TrimSpace(spCfg.PreTestRecord)
	if preTestRecord == "" {
		preTestRecord = defaultPreTestRecord
	}
	qtype := dnspool.QueryType(preTestRecord)
	want := spCfg.Want
	if want <= 0 {
		want = defaultPoolWant
	}
	historyPath := c.historyFilePath()
	history := dnspool.LoadHistory(historyPath)
	history.Sort(candidates)
	poolLog := smartPoolLogger{log: logger.New("MasterDnsVPN SmartPool", c.logLevel)}

	poolReady := make(chan struct{})
	var poolOnce sync.Once
	var probeEmptyErr atomic.Bool

	go func() {
		added := pool.Fill(ctx, dnspool.FillOptions{
			Candidates:  candidates,
			Want:        want,
			Concurrency: defaultPoolConcurrency,
			History:     history,
			Logger:      poolLog,
			OnFirst: func() {
				poolOnce.Do(func() { close(poolReady) })
			},
			Probe: func(pCtx context.Context, address string) error {
				c.probeTotal.Add(1)
				resp, err := dnspool.Probe(pCtx, address, preTestDomain, qtype)
				if err := dnspool.CheckAnswer(address, resp, err); err != nil {
					if c.probeDnsOk.Load() == 0 {
						c.lastProbeErr.Store("dns: " + err.Error())
					}
					return err
				}
				c.probeDnsOk.Add(1)
				if err := probeTunnel(pCtx, app, address); err != nil {
					c.lastProbeErr.Store(err.Error())
					return err
				}
				c.probeTunnelOk.Add(1)
				return nil
			},
		})
		if added == 0 && ctx.Err() == nil {
			probeEmptyErr.Store(true)
			poolOnce.Do(func() { close(poolReady) })
		}
	}()

	go func() {
		defer func() {
			_ = pool.Close()
			c.mu.Lock()
			c.pool = nil
			c.mu.Unlock()
			close(done)
		}()

		select {
		case <-poolReady:
		case <-ctx.Done():
			c.mu.Lock()
			c.running = false
			c.mu.Unlock()
			return
		}

		if probeEmptyErr.Load() || pool.Working() == 0 {
			err := fmt.Errorf("masterdns smart_pool: none of %d resolver candidates answered the tunnel probe", len(candidates))
			c.mu.Lock()
			c.running = false
			c.runErr = err
			c.mu.Unlock()
			return
		}

		err := app.Run(ctx)
		c.mu.Lock()
		c.running = false
		c.runErr = err
		c.mu.Unlock()
	}()

	return nil
}

func probeTunnel(ctx context.Context, app *client.Client, address string) error {
	probes, err := app.TunnelProbes()
	if err != nil {
		return err
	}
	for _, probe := range probes {
		query := new(mDNS.Msg)
		if err := query.Unpack(probe.Query); err != nil {
			return fmt.Errorf("tunnel %s unpack: %w", probe.Name, err)
		}
		resp, err := dnspool.Exchange(ctx, address, query)
		if err != nil {
			return fmt.Errorf("tunnel %s exchange: %w", probe.Name, err)
		}
		packed, err := resp.Pack()
		if err != nil {
			return fmt.Errorf("tunnel %s pack: %w", probe.Name, err)
		}
		if err := probe.Check(packed); err != nil {
			return fmt.Errorf("tunnel %s verify: %w", probe.Name, err)
		}
	}
	return nil
}

func (c *MasterDnsClient) historyFilePath() string {
	// Scope Smart Pool history by tunnel domains so a misconfigured domain never poisons fast
	// public resolvers for another configuration.
	sum := sha256.Sum256([]byte(strings.ToLower(strings.Join(c.domains, ","))))
	tag := hex.EncodeToString(sum[:6])
	return filepath.Join(c.workDir, "smart_pool_history_"+tag+".json")
}

func (c *MasterDnsClient) resolveSmartPoolConfig() SmartPoolConfig {
	var cfg SmartPoolConfig
	raw, err := os.ReadFile(filepath.Join(c.workDir, smartPoolConfigFile))
	if err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &cfg)
	} else if err != nil && !errors.Is(err, os.ErrNotExist) {
		_ = err
	}
	if c.smartPoolOverride != nil {
		if c.smartPoolOverride.Enabled != nil {
			cfg.Enabled = c.smartPoolOverride.Enabled
		}
		if c.smartPoolOverride.LoadBalance != "" {
			cfg.LoadBalance = c.smartPoolOverride.LoadBalance
		}
		if c.smartPoolOverride.Want > 0 {
			cfg.Want = c.smartPoolOverride.Want
		}
		if c.smartPoolOverride.Country != "" {
			cfg.Country = c.smartPoolOverride.Country
		}
	}
	return cfg
}

// Stop tears the tunnel down and waits briefly for the run loop to unwind.
func (c *MasterDnsClient) Stop() {
	if c == nil {
		return
	}
	c.mu.Lock()
	cancel := c.cancel
	done := c.done
	pool := c.pool
	c.cancel = nil
	c.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if pool != nil {
		_ = pool.Close()
	}
	if done != nil {
		select {
		case <-done:
		case <-time.After(5 * time.Second):
		}
	}

	c.mu.Lock()
	c.app = nil
	c.pool = nil
	c.done = nil
	c.running = false
	c.mu.Unlock()
	netutil.SetProtectFD(nil)
}

// IsRunning reports whether the tunnel's run loop is still alive.
func (c *MasterDnsClient) IsRunning() bool {
	if c == nil {
		return false
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.running
}

// LastError is the error the run loop exited with, if any (empty while running or after a clean stop).
func (c *MasterDnsClient) LastError() string {
	if c == nil {
		return ""
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.runErr == nil {
		return ""
	}
	return c.runErr.Error()
}

// writeConfigFiles materialises the resolver list and JSON config for direct (non-SmartPool) mode.
// Kept as a zero-arg helper for existing unit tests; Start calls writeConfigFilesForResolvers.
func (c *MasterDnsClient) writeConfigFiles() error {
	return c.writeConfigFilesForResolvers(c.resolvers, false, 0)
}

// writeConfigFilesForResolvers materialises client_resolvers.txt and client_config.json.
// Caller holds c.mu.
func (c *MasterDnsClient) writeConfigFilesForResolvers(effectiveResolvers []string, smartPoolActive bool, poolDownloadPollWindow int) error {
	if err := os.MkdirAll(c.workDir, 0o700); err != nil {
		return fmt.Errorf("masterdns: work dir: %w", err)
	}
	c.resolverPath = filepath.Join(c.workDir, "client_resolvers.txt")
	c.configPath = filepath.Join(c.workDir, "client_config.json")

	resolverFile := strings.Join(effectiveResolvers, "\n") + "\n"
	if err := os.WriteFile(c.resolverPath, []byte(resolverFile), 0o600); err != nil {
		return fmt.Errorf("masterdns: resolver file: %w", err)
	}

	cfg := map[string]any{
		"PROTOCOL_TYPE":                   "SOCKS5",
		"DOMAINS":                         c.domains,
		"DATA_ENCRYPTION_METHOD":          c.encryptionMethod,
		"ENCRYPTION_KEY":                  c.encryptionKey,
		"LISTEN_IP":                       c.listenHost,
		"LISTEN_PORT":                     c.listenPort,
		"SOCKS5_AUTH":                     c.socksUser != "" || c.socksPass != "",
		"SOCKS5_USER":                     c.socksUser,
		"SOCKS5_PASS":                     c.socksPass,
		"LOCAL_DNS_ENABLED":               false,
		"LOCAL_DNS_CACHE_PERSIST_TO_FILE": false,
		"SAVE_MTU_SERVERS_TO_FILE":        false,
		"LOG_LEVEL":                       c.logLevel,
		// Do not pack multiple ACKs into one DNS query: every upstream query is a downstream
		// response slot on the server, so batching ACKs caps multi-stream and pipelined downloads.
		"MAX_PACKETS_PER_BATCH":                 1,
		"DOWNLOAD_POLL_WINDOW":                  4,
		"PING_AGGRESSIVE_INTERVAL_SECONDS":      0.05,
		"DISPATCHER_IDLE_POLL_INTERVAL_SECONDS": 0.002,
		"RX_TX_WORKERS":                         8,
	}
	if smartPoolActive {
		// Recursive resolvers can rate-limit bursts of independent queries.
		cfg["DOWNLOAD_POLL_WINDOW"] = poolDownloadPollWindow
		// Behind Smart Pool the MasterDNS client sees one local 127.0.0.1 endpoint; packet fan-out
		// happens inside the pool (SpreadCount), so keep client duplication at 1 to avoid redundant
		// loopback copies.
		cfg["PACKET_DUPLICATION_COUNT"] = 1
		cfg["SETUP_PACKET_DUPLICATION_COUNT"] = 1
	} else {
		if c.balancingStrategy > 0 {
			cfg["RESOLVER_BALANCING_STRATEGY"] = c.balancingStrategy
		}
		if c.packetDuplication > 0 {
			cfg["PACKET_DUPLICATION_COUNT"] = c.packetDuplication
			cfg["SETUP_PACKET_DUPLICATION_COUNT"] = c.packetDuplication
		}
	}
	if c.uploadCompression > 0 {
		cfg["UPLOAD_COMPRESSION_TYPE"] = c.uploadCompression
	}
	if c.downloadCompression > 0 {
		cfg["DOWNLOAD_COMPRESSION_TYPE"] = c.downloadCompression
	}

	raw, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return fmt.Errorf("masterdns: config encode: %w", err)
	}
	if err := os.WriteFile(c.configPath, raw, 0o600); err != nil {
		return fmt.Errorf("masterdns: config file: %w", err)
	}
	return nil
}

// splitList accepts the comma/newline separated lists gomobile forces us to pass as strings.
func splitList(value string) []string {
	fields := strings.FieldsFunc(value, func(r rune) bool {
		return r == ',' || r == '\n' || r == '\r' || r == ';' || r == ' ' || r == '\t'
	})
	out := make([]string, 0, len(fields))
	seen := make(map[string]struct{}, len(fields))
	for _, field := range fields {
		field = strings.TrimSpace(field)
		if field == "" {
			continue
		}
		if _, dup := seen[field]; dup {
			continue
		}
		seen[field] = struct{}{}
		out = append(out, field)
	}
	return out
}
