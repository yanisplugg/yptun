//! UniFFI bindings for YPtun's Rust TCP & batch latency prober.

use yptun_core::adblock_proxy;
use yptun_core::pings;

/// One host:port target for [`ping_tcp_batch`].
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TcpPingTarget {
    pub host: String,
    pub port: u16,
}

#[uniffi::export]
pub fn ping_tcp(host: String, port: u16, timeout_ms: u32, attempts: u32) -> Option<i64> {
    pings::tcp_ping(&host, port, timeout_ms as u64, attempts)
}

#[uniffi::export]
pub fn ping_tcp_batch(
    targets: Vec<TcpPingTarget>,
    timeout_ms: u32,
    attempts: u32,
    max_parallelism: u32,
) -> Vec<Option<i64>> {
    let core_targets: Vec<pings::TcpPingTarget> = targets
        .into_iter()
        .map(|t| pings::TcpPingTarget {
            host: t.host,
            port: t.port,
        })
        .collect();
    pings::tcp_ping_batch(
        &core_targets,
        timeout_ms as u64,
        attempts,
        max_parallelism as usize,
    )
}

#[uniffi::export]
pub fn ping_is_ip_literal(host: String) -> bool {
    adblock_proxy::is_ip_literal(&host)
}
