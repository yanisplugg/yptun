//! High-performance ad-blocking & TLS inspection engine for YPtun's `MaxPlus` mode.
//!
//! Keeps hot-path host/URL filtering, TLS ClientHello SNI extraction, and HTML cosmetic
//! CSS injection (including gzip decompression) off the JVM heap with zero extra C deps.

use std::collections::HashSet;
use std::io::Read;
use std::net::IpAddr;
use std::sync::RwLock;

use flate2::read::GzDecoder;

/// Maximum uncompressed HTML size we buffer for cosmetic CSS injection (4 MB).
pub const MAX_HTML_INJECT_BYTES: usize = 4_000_000;

/// Hosts that must never be TLS-intercepted (DoH/DoT, Google/Chrome pinning, banking, messengers).
pub const EXEMPT_SUFFIXES: &[&str] = &[
    // DoH / DoT DNS providers
    "cloudflare-dns.com",
    "dns.google",
    "dns.quad9.net",
    "dns.adguard-dns.com",
    "doh.opendns.com",
    "dns.nextdns.io",
    // Google / Chrome / Play services
    "google.com",
    "google.ru",
    "googleapis.com",
    "gstatic.com",
    "googleusercontent.com",
    "gvt1.com",
    "gvt2.com",
    "android.com",
    // Banking, payments, government & auth
    "sberbank.ru",
    "online.sberbank.ru",
    "tbank.ru",
    "tinkoff.ru",
    "alfabank.ru",
    "vtb.ru",
    "gazprombank.ru",
    "raiffeisen.ru",
    "gosuslugi.ru",
    "nalog.gov.ru",
    "paypal.com",
    "stripe.com",
    "visa.com",
    "mastercard.com",
    // Messengers & app stores with strict pinning
    "telegram.org",
    "t.me",
    "whatsapp.com",
    "whatsapp.net",
    "signal.org",
    "fbcdn.net",
    "instagram.com",
    "apple.com",
    "icloud.com",
    // Crypto / password managers
    "1password.com",
    "bitwarden.com",
    "binance.com",
    "bybit.com",
];

/// Ad/tracking hostnames blocked completely (exact or subdomain match).
pub const BLOCKED_HOSTS: &[&str] = &[
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "an.yandex.ru",
    "an.yandex.net",
    "yabs.yandex.ru",
    "yabs.yandex.net",
    "bs.yandex.ru",
    "awaps.yandex.ru",
    "ads.adfox.ru",
    "yandexadexchange.net",
    "ads.vk.com",
    "ad.mail.ru",
    "top-fwz1.mail.ru",
    "mc.yandex.ru",
    "mc.yandex.com",
    "pagead2.googlesyndication.com",
    "adservice.google.com",
    "ads.youtube.com",
    "app-measurement.com",
    "firebaselogging-pa.googleapis.com",
];

/// Ad/tracking/telemetry URL path & query substrings (matched case-insensitively).
pub const BLOCKED_URL_PATTERNS: &[&str] = &[
    "/pagead/",
    "/ptracking",
    "/api/stats/ads",
    "/get_midroll_info",
    "/youtubei/v1/player/ad_break",
    "/ad_data_204",
    "/adserver/",
    "/adfox/",
    "/ads/banner",
    "/ads/vast",
    "/vast.xml",
    "/vmap.xml",
    "/get-direct/",
    "/get-yabs_performance/",
    "/get-adfox/",
    "/yabs/",
    "/bs/meta/",
    "/bs/count/",
    "/an-yandex/",
    "/pcode/",
    "/preroll",
    "/midroll",
    "/telemetry/",
    "/metrika/",
    "/pixel.gif",
    "/doubleclick/",
    "ad_type=",
    "&adunit=",
    "?adunit=",
    "utm_ad=",
];

/// Cosmetic CSS injected into `text/html` pages in `MaxPlus` mode.
pub const COSMETIC_STYLE_TAG: &str = concat!(
    "<style id=\"yptun-adblock-cosmetic\">",
    "[id*=\"yandex_rtb\"],[class*=\"yandex_rtb\"],",
    "[id^=\"ya_rtb\"],[class*=\"ya-rtb\"],",
    "[id^=\"adfox_\"],[class*=\"adfox\"],",
    ".serp-adv__item,[data-fast-name=\"adv\"],.AdvBanner,.adv-banner,",
    "[class*=\"DirectBanner\"],[class*=\"AdvCard\"],",
    ".ytd-ad-slot-renderer,.ytp-ad-module,.ytp-ad-overlay-container,",
    ".video-ads,[aria-label=\"Реклама\"],[data-ad-slot],",
    "ins.adsbygoogle,amp-ad,div[id^=\"google_ads_\"]",
    "{display:none!important;visibility:hidden!important;height:0!important;}",
    "</style>"
);

/// Result of injecting cosmetic CSS into an HTML response body.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InjectedHtml {
    pub body: Vec<u8>,
    /// True when the input was gzip-decompressed (caller should drop `Content-Encoding`).
    pub decompressed: bool,
}

/// Thread-safe host bypass tracker + stateless rule matching helpers.
#[derive(Debug, Default)]
pub struct AdblockFilter {
    auto_bypassed: RwLock<HashSet<String>>,
}

impl AdblockFilter {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn mark_bypassed(&self, host: &str) {
        let normalized = normalize_host(host);
        if normalized.is_empty() {
            return;
        }
        if let Ok(mut set) = self.auto_bypassed.write() {
            set.insert(normalized);
        }
    }

    pub fn is_auto_bypassed(&self, host: &str) -> bool {
        let normalized = normalize_host(host);
        if normalized.is_empty() {
            return false;
        }
        self.auto_bypassed
            .read()
            .map(|set| set.contains(&normalized))
            .unwrap_or(false)
    }

    pub fn should_bypass_host(&self, host: &str) -> bool {
        let normalized = normalize_host(host);
        if normalized.is_empty() || is_ip_literal(&normalized) {
            return true;
        }
        if matches_suffix_list(&normalized, EXEMPT_SUFFIXES) {
            return true;
        }
        self.auto_bypassed
            .read()
            .map(|set| set.contains(&normalized))
            .unwrap_or(false)
    }
}

/// Lowercases and strips whitespace / trailing dot / optional port.
pub fn normalize_host(host: &str) -> String {
    let trimmed = host.trim().trim_end_matches('.');
    // Strip brackets/port for IPv4 or domain names; preserve bare IPv6 literals.
    let without_port = if let Some(rest) = trimmed.strip_prefix('[') {
        rest.split(']').next().unwrap_or(rest)
    } else if trimmed.matches(':').count() == 1 {
        trimmed.split(':').next().unwrap_or(trimmed)
    } else {
        trimmed
    };
    without_port.trim_end_matches('.').to_ascii_lowercase()
}

pub fn is_ip_literal(host: &str) -> bool {
    let trimmed = host.trim().trim_start_matches('[').trim_end_matches(']');
    trimmed.parse::<IpAddr>().is_ok()
}

fn matches_suffix_list(normalized_host: &str, list: &[&str]) -> bool {
    list.iter()
        .any(|suffix| normalized_host == *suffix || (normalized_host.ends_with(suffix) && normalized_host.as_bytes().get(normalized_host.len() - suffix.len() - 1) == Some(&b'.')))
}

pub fn is_exempt_host(host: &str) -> bool {
    let normalized = normalize_host(host);
    !normalized.is_empty() && matches_suffix_list(&normalized, EXEMPT_SUFFIXES)
}

pub fn is_blocked_host(host: &str) -> bool {
    let normalized = normalize_host(host);
    !normalized.is_empty() && matches_suffix_list(&normalized, BLOCKED_HOSTS)
}

/// Returns true when the HTTP(S) request should be blocked with `204 No Content`.
pub fn should_block_url(host: &str, path_and_query: &str) -> bool {
    if is_blocked_host(host) {
        return true;
    }
    if path_and_query.is_empty() {
        return false;
    }
    let lower = path_and_query.to_ascii_lowercase();
    BLOCKED_URL_PATTERNS.iter().any(|p| lower.contains(p))
}

/// Extracts the Server Name Indication (SNI) hostname from a TLS ClientHello record.
pub fn parse_tls_sni(record: &[u8]) -> Option<String> {
    if record.len() < 43 || record[0] != 0x16 || record[5] != 0x01 {
        return None;
    }
    // record(5) + handshake(4) + version(2) + random(32)
    let mut pos = 5 + 4 + 2 + 32;
    let session_id_len = *record.get(pos)? as usize;
    pos = pos.checked_add(1 + session_id_len)?;

    let cipher_len = read_u16_be(record, pos)? as usize;
    pos = pos.checked_add(2 + cipher_len)?;

    let comp_len = *record.get(pos)? as usize;
    pos = pos.checked_add(1 + comp_len)?;

    let ext_total_len = read_u16_be(record, pos)? as usize;
    pos = pos.checked_add(2)?;
    let end = record.len().min(pos.checked_add(ext_total_len)?);

    while pos + 4 <= end {
        let ext_type = read_u16_be(record, pos)?;
        let ext_len = read_u16_be(record, pos + 2)? as usize;
        pos += 4;
        if pos + ext_len > end {
            break;
        }
        if ext_type == 0x0000 && ext_len >= 5 {
            let name_type = record[pos + 2];
            let name_len = read_u16_be(record, pos + 3)? as usize;
            if name_type == 0x00 && pos + 5 + name_len <= end {
                let slice = &record[pos + 5..pos + 5 + name_len];
                if let Ok(s) = std::str::from_utf8(slice) {
                    return Some(s.to_owned());
                }
                return None;
            }
        }
        pos += ext_len;
    }
    None
}

fn read_u16_be(buf: &[u8], offset: usize) -> Option<u16> {
    let hi = *buf.get(offset)? as u16;
    let lo = *buf.get(offset + 1)? as u16;
    Some((hi << 8) | lo)
}

/// Finds `needle` (ASCII lowercase) inside `haystack` case-insensitively without allocating.
fn find_ascii_ci(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.is_empty() || haystack.len() < needle.len() {
        return None;
    }
    haystack
        .windows(needle.len())
        .position(|w| w.eq_ignore_ascii_case(needle))
}

/// Injects [`COSMETIC_STYLE_TAG`] into an HTML body (plain or gzip-encoded).
///
/// Returns `None` if:
/// - the content encoding is unsupported (e.g. `br`/`zstd`),
/// - the decompressed body exceeds [`MAX_HTML_INJECT_BYTES`],
/// - the style tag is already present, or
/// - gzip decoding fails.
pub fn inject_cosmetic_style(body: &[u8], content_encoding: &str) -> Option<InjectedHtml> {
    let enc = content_encoding.trim().to_ascii_lowercase();
    let (plain, decompressed) = match enc.as_str() {
        "" | "identity" => {
            if body.len() > MAX_HTML_INJECT_BYTES {
                return None;
            }
            (body.to_vec(), false)
        }
        "gzip" | "x-gzip" => {
            let mut decoder = GzDecoder::new(body);
            let mut out = Vec::new();
            let mut limited = (&mut decoder).take((MAX_HTML_INJECT_BYTES + 1) as u64);
            limited.read_to_end(&mut out).ok()?;
            if out.len() > MAX_HTML_INJECT_BYTES {
                return None;
            }
            (out, true)
        }
        _ => return None,
    };

    // Avoid double-injecting on nested/cached HTML.
    if find_ascii_ci(&plain, b"yptun-adblock-cosmetic").is_some() {
        return None;
    }

    let tag = COSMETIC_STYLE_TAG.as_bytes();
    let insert_at = if let Some(idx) = find_ascii_ci(&plain, b"</head>") {
        idx
    } else if let Some(idx) = find_ascii_ci(&plain, b"<body") {
        // Insert right after the opening <body ...> tag when no </head> is present.
        plain[idx..]
            .iter()
            .position(|&b| b == b'>')
            .map(|rel| idx + rel + 1)
            .unwrap_or(0)
    } else if find_ascii_ci(&plain, b"<html").is_some() {
        0
    } else {
        return None;
    };

    let mut result = Vec::with_capacity(plain.len() + tag.len());
    result.extend_from_slice(&plain[..insert_at]);
    result.extend_from_slice(tag);
    result.extend_from_slice(&plain[insert_at..]);

    Some(InjectedHtml {
        body: result,
        decompressed,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use std::io::Write;

    #[test]
    fn exempt_and_blocked_host_matching() {
        assert!(is_exempt_host("accounts.google.com"));
        assert!(is_exempt_host("SBERBANK.RU."));
        assert!(is_exempt_host("cloudflare-dns.com:443"));
        assert!(!is_exempt_host("notgoogle.com"));
        assert!(!is_exempt_host("ya.ru"));

        assert!(is_blocked_host("an.yandex.ru"));
        assert!(is_blocked_host("sub.doubleclick.net"));
        assert!(!is_blocked_host("notdoubleclick.net"));
        assert!(!is_blocked_host("ya.ru"));
    }

    #[test]
    fn url_pattern_blocking() {
        assert!(should_block_url("example.com", "/ads/banner?id=1"));
        assert!(should_block_url("youtube.com", "/youtubei/v1/player/ad_break"));
        assert!(should_block_url("ya.ru", "/pagead/js/adsbygoogle.js"));
        assert!(should_block_url("mc.yandex.ru", "/watch/123"));
        assert!(!should_block_url("ya.ru", "/search/?text=rust"));
    }

    #[test]
    fn auto_bypass_tracker() {
        let f = AdblockFilter::new();
        assert!(!f.should_bypass_host("example.com"));
        assert!(f.should_bypass_host("127.0.0.1"));
        assert!(f.should_bypass_host("::1"));
        assert!(f.should_bypass_host("online.sberbank.ru"));

        f.mark_bypassed("Pinned.Example.COM.");
        assert!(f.should_bypass_host("pinned.example.com"));
    }

    #[test]
    fn parse_tls_sni_extracts_hostname() {
        let host = b"ya.ru";
        let sni_ext_len = 2 + 1 + 2 + host.len();
        let ext_total = 4 + sni_ext_len;
        let mut rec = Vec::new();
        // TLS record header: handshake(0x16), TLS 1.0, len placeholder
        rec.extend_from_slice(&[0x16, 0x03, 0x01, 0x00, 0x00]);
        // Handshake header: ClientHello(0x01), len placeholder
        rec.extend_from_slice(&[0x01, 0x00, 0x00, 0x00]);
        // Client version + 32-byte random
        rec.extend_from_slice(&[0x03, 0x03]);
        rec.extend_from_slice(&[0u8; 32]);
        // Session ID len = 0
        rec.push(0);
        // Cipher suites len = 2
        rec.extend_from_slice(&[0x00, 0x02, 0x13, 0x01]);
        // Compression methods len = 1
        rec.extend_from_slice(&[0x01, 0x00]);
        // Extensions total length
        rec.extend_from_slice(&(ext_total as u16).to_be_bytes());
        // SNI extension
        rec.extend_from_slice(&[0x00, 0x00]);
        rec.extend_from_slice(&(sni_ext_len as u16).to_be_bytes());
        rec.extend_from_slice(&((sni_ext_len - 2) as u16).to_be_bytes());
        rec.push(0x00); // host_name
        rec.extend_from_slice(&(host.len() as u16).to_be_bytes());
        rec.extend_from_slice(host);

        assert_eq!(parse_tls_sni(&rec).as_deref(), Some("ya.ru"));
        assert_eq!(parse_tls_sni(b"GET / HTTP/1.1"), None);
    }

    #[test]
    fn injects_cosmetic_style_plain_and_gzip() {
        let html = b"<html><HEAD><title>Test</title></HEAD><body>hi</body></html>";
        let plain = inject_cosmetic_style(html, "").unwrap();
        assert!(!plain.decompressed);
        let text = String::from_utf8(plain.body.clone()).unwrap();
        assert!(text.contains("yptun-adblock-cosmetic"));
        assert!(text.find("yptun-adblock-cosmetic").unwrap() < text.find("</HEAD>").unwrap());
        // No double injection
        assert!(inject_cosmetic_style(&plain.body, "").is_none());

        // Gzipped HTML
        let mut gz = GzEncoder::new(Vec::new(), Compression::fast());
        gz.write_all(b"<html><body class=\"x\">hello</body></html>").unwrap();
        let compressed = gz.finish().unwrap();
        let res = inject_cosmetic_style(&compressed, "gzip").unwrap();
        assert!(res.decompressed);
        let gz_text = String::from_utf8(res.body).unwrap();
        assert!(gz_text.contains("<body class=\"x\"><style id=\"yptun-adblock-cosmetic\">"));

        // Unsupported encoding
        assert!(inject_cosmetic_style(html, "br").is_none());
    }
}
