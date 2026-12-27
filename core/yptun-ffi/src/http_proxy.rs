//! UniFFI wrapper around `yptun_core::http_proxy_bridge::HttpProxyBridge`.
//!
//! Runs the desktop HTTP/HTTPS <-> SOCKS5 proxy bridge completely in Rust so user
//! traffic never crosses the JVM heap.

use std::sync::Arc;

use yptun_core::http_proxy_bridge::{self, HttpProxyBridge};

/// Local HTTP/HTTPS proxy forwarding to an upstream SOCKS5 listener (e.g. sing-box / xray).
#[derive(uniffi::Object)]
pub struct RustHttpProxyBridge {
    inner: HttpProxyBridge,
}

#[uniffi::export]
impl RustHttpProxyBridge {
    #[uniffi::constructor]
    pub fn new(
        listen_host: String,
        listen_port: u16,
        socks_host: String,
        socks_port: u16,
        socks_username: String,
        socks_password: String,
    ) -> Arc<Self> {
        let mut bridge = HttpProxyBridge::new(&listen_host, listen_port, &socks_host, socks_port, |_| {});
        if !socks_username.trim().is_empty() {
            bridge = bridge.with_auth(&socks_username, &socks_password);
        }
        Arc::new(Self { inner: bridge })
    }

    pub fn start(&self) -> bool {
        self.inner.start()
    }

    pub fn stop(&self) {
        self.inner.stop();
    }

    /// The bound TCP port while running (0 when stopped).
    pub fn local_port(&self) -> u16 {
        self.inner.local_addr().map(|a| a.port()).unwrap_or(0)
    }
}

#[uniffi::export]
pub fn http_proxy_port_for(socks_port: i32) -> i32 {
    http_proxy_bridge::http_port_for(socks_port)
}
