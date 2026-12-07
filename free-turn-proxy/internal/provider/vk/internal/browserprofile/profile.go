package browserprofile

import (
	"crypto/sha256"
	"encoding/binary"
	"strings"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/bogdanfinn/tls-client/profiles"
)

const (
	chromeSecChUa = `"Google Chrome";v="146", "Chromium";v="146", "Not)A;Brand";v="24"`

	uaWindows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36"
	uaMac     = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36"
	uaAndroid = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"
)

type Platform string

const (
	Desktop Platform = "desktop"
	Mobile  Platform = "mobile"
)

func PlatformFromString(s string) Platform {
	if s == string(Mobile) {
		return Mobile
	}
	return Desktop
}

type Profile struct {
	Platform        Platform
	UserAgent       string
	SecChUa         string
	SecChUaMobile   string
	SecChUaPlatform string
	AcceptLanguage  string
}

var chromeHeaderOrder = []string{
	"content-length",
	"sec-ch-ua-platform",
	"user-agent",
	"sec-ch-ua",
	"content-type",
	"sec-ch-ua-mobile",
	"accept",
	"origin",
	"sec-fetch-site",
	"sec-fetch-mode",
	"sec-fetch-dest",
	"referer",
	"accept-encoding",
	"accept-language",
	"cookie",
	"priority",
}

type spec struct {
	userAgent  string
	chPlatform string
}

var desktopSpecs = []spec{
	{userAgent: uaWindows, chPlatform: `"Windows"`},
	{userAgent: uaMac, chPlatform: `"macOS"`},
}

var mobileSpecs = []spec{
	{userAgent: uaAndroid, chPlatform: `"Android"`},
}

// For выбирает детерминированный профиль браузера по платформе и seed.
func For(p Platform, seed string) Profile {
	specs := desktopSpecs
	if p == Mobile {
		specs = mobileSpecs
	} else {
		p = Desktop
	}

	sum := sha256.Sum256([]byte(seed))
	s := specs[binary.BigEndian.Uint64(sum[:8])%uint64(len(specs))]

	profile := Profile{
		Platform:        p,
		SecChUa:         chromeSecChUa,
		SecChUaMobile:   "?0",
		SecChUaPlatform: s.chPlatform,
		AcceptLanguage:  "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7",
		UserAgent:       s.userAgent,
	}
	if p == Mobile {
		profile.SecChUaMobile = "?1"
	}
	return profile
}

func (Profile) ClientProfile() profiles.ClientProfile {
	return profiles.Chrome_146
}

// ApplyFhttp выставляет заголовки в порядке Chrome; при кастомном overrideUA
// опускает sec-ch-ua*, чтобы client hints не противоречили User-Agent.
func ApplyFhttp(req *fhttp.Request, profile Profile, overrideUA string) {
	ua := strings.TrimSpace(overrideUA)
	if ua == "" || ua == profile.UserAgent {
		req.Header.Set("User-Agent", profile.UserAgent)
		req.Header.Set("sec-ch-ua", profile.SecChUa)
		req.Header.Set("sec-ch-ua-mobile", profile.SecChUaMobile)
		req.Header.Set("sec-ch-ua-platform", profile.SecChUaPlatform)
	} else {
		req.Header.Set("User-Agent", ua)
	}
	req.Header.Set("Accept-Language", profile.AcceptLanguage)
	req.Header.Set("Priority", "u=1, i")
	req.Header[fhttp.HeaderOrderKey] = chromeHeaderOrder
}
