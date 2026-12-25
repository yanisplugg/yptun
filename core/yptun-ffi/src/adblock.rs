//! UniFFI bindings for YPtun's Rust ad-blocking & TLS inspection helpers (`MaxPlus`).

use yptun_core::adblock_proxy;

/// Result of injecting cosmetic CSS into an HTML response body.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AdblockInjectedHtml {
    pub body: Vec<u8>,
    pub decompressed: bool,
}

#[uniffi::export]
pub fn adblock_should_block_url(host: String, path_and_query: String) -> bool {
    adblock_proxy::should_block_url(&host, &path_and_query)
}

#[uniffi::export]
pub fn adblock_is_exempt_host(host: String) -> bool {
    adblock_proxy::is_exempt_host(&host)
}

#[uniffi::export]
pub fn adblock_is_blocked_host(host: String) -> bool {
    adblock_proxy::is_blocked_host(&host)
}

#[uniffi::export]
pub fn adblock_is_ip_literal(host: String) -> bool {
    adblock_proxy::is_ip_literal(&host)
}

#[uniffi::export]
pub fn adblock_parse_tls_sni(record: Vec<u8>) -> Option<String> {
    adblock_proxy::parse_tls_sni(&record)
}

#[uniffi::export]
pub fn adblock_inject_cosmetic_html(
    body: Vec<u8>,
    content_encoding: String,
) -> Option<AdblockInjectedHtml> {
    adblock_proxy::inject_cosmetic_style(&body, &content_encoding).map(|res| AdblockInjectedHtml {
        body: res.body,
        decompressed: res.decompressed,
    })
}

#[uniffi::export]
pub fn adblock_cosmetic_style_tag() -> String {
    adblock_proxy::COSMETIC_STYLE_TAG.to_owned()
}
