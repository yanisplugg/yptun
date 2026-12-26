//! Stateless UniFFI bindings for full-fidelity `SingBoxConfig` and `XrayConfig` generation.
//!
//! Options cross the boundary as JSON DTOs mirroring `SingBoxOptions`, `XrayOptions`, and
//! `RawOptions` so every flag (chained olcRTC, WireGuard base, cascade proxy, WARP relay,
//! FakeDNS spec, split tunneling, etc.) passes through without altering `yptun-core`.

use serde::Deserialize;
use yptun_core::model::ProxyProfile;
use yptun_core::routing::{RoutingProfile, RoutingRules, TrafficSettings};
use yptun_core::singbox::config::{self as singbox_config, SingBoxOptions, WarpRelay};
use yptun_core::transports::{AdvancedCoreConfig, FakeDnsSpec};
use yptun_core::xray::config::{self as xray_config, RawOptions, XrayOptions};

use crate::{from_json, FfiError};

#[derive(Debug, Clone, Deserialize)]
struct WarpRelayDto {
    listen_port: i32,
    target_host: String,
    target_port: i32,
}

impl From<WarpRelayDto> for WarpRelay {
    fn from(w: WarpRelayDto) -> Self {
        Self {
            listen_port: w.listen_port,
            target_host: w.target_host,
            target_port: w.target_port,
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
struct SingBoxOptionsDto {
    listen_port: Option<i32>,
    listen_host: Option<String>,
    socks_username: String,
    socks_password: String,
    olcrtc_chain_port: Option<i32>,
    olcrtc_chain_user: String,
    olcrtc_chain_pass: String,
    log_level: Option<String>,
    auto_detect_interface: bool,
    routing: RoutingRules,
    traffic: TrafficSettings,
    wireguard_base: Option<ProxyProfile>,
    dns_strategy_override: Option<String>,
    advanced: Option<AdvancedCoreConfig>,
    routing_profile: Option<RoutingProfile>,
    singbox_geosite_base: String,
    singbox_geoip_base: String,
    block_quic: Option<bool>,
    force_family_resolve: Option<bool>,
    allow_local_resolve: Option<bool>,
    direct_via_base: bool,
    sniff_override_destination: bool,
    second_profile: Option<ProxyProfile>,
    warp_relay: Option<WarpRelayDto>,
    fake_dns_spec: Option<FakeDnsSpec>,
    tun_mode: bool,
    split_tunnel_mode: Option<String>,
    split_tunnel_processes: Vec<String>,
    tun_exclude_addresses: Vec<String>,
    hijack_dns: bool,
    log_file_path: Option<String>,
    remote_dns_over_https: bool,
    force_fake_dns: bool,
    mixed_inbound: bool,
    match_apps_by_process: bool,
    tproxy_port: Option<i32>,
    prefer_tcp_remote_dns: bool,
    cache_file_path: Option<String>,
}

impl From<SingBoxOptionsDto> for SingBoxOptions {
    fn from(d: SingBoxOptionsDto) -> Self {
        let def = SingBoxOptions::default();
        Self {
            listen_port: d.listen_port.unwrap_or(def.listen_port),
            listen_host: d.listen_host.unwrap_or(def.listen_host),
            socks_username: d.socks_username,
            socks_password: d.socks_password,
            olcrtc_chain_port: d.olcrtc_chain_port,
            olcrtc_chain_user: d.olcrtc_chain_user,
            olcrtc_chain_pass: d.olcrtc_chain_pass,
            log_level: d.log_level.unwrap_or(def.log_level),
            auto_detect_interface: d.auto_detect_interface,
            routing: d.routing,
            traffic: d.traffic,
            wireguard_base: d.wireguard_base,
            dns_strategy_override: d.dns_strategy_override,
            advanced: d.advanced,
            routing_profile: d.routing_profile,
            singbox_geosite_base: d.singbox_geosite_base,
            singbox_geoip_base: d.singbox_geoip_base,
            block_quic: d.block_quic.unwrap_or(def.block_quic),
            force_family_resolve: d.force_family_resolve.unwrap_or(def.force_family_resolve),
            allow_local_resolve: d.allow_local_resolve.unwrap_or(def.allow_local_resolve),
            direct_via_base: d.direct_via_base,
            sniff_override_destination: d.sniff_override_destination,
            second_profile: d.second_profile,
            warp_relay: d.warp_relay.map(Into::into),
            fake_dns_spec: d.fake_dns_spec,
            tun_mode: d.tun_mode,
            split_tunnel_mode: d.split_tunnel_mode.unwrap_or(def.split_tunnel_mode),
            split_tunnel_processes: d.split_tunnel_processes,
            tun_exclude_addresses: d.tun_exclude_addresses,
            hijack_dns: d.hijack_dns,
            log_file_path: d.log_file_path,
            remote_dns_over_https: d.remote_dns_over_https,
            force_fake_dns: d.force_fake_dns,
            mixed_inbound: d.mixed_inbound,
            match_apps_by_process: d.match_apps_by_process,
            tproxy_port: d.tproxy_port,
            prefer_tcp_remote_dns: d.prefer_tcp_remote_dns,
            cache_file_path: d.cache_file_path,
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
struct XrayOptionsDto {
    listen_port: Option<i32>,
    listen_host: Option<String>,
    socks_username: String,
    socks_password: String,
    olcrtc_chain_port: Option<i32>,
    olcrtc_chain_user: String,
    olcrtc_chain_pass: String,
    log_level: Option<String>,
    traffic: TrafficSettings,
    wireguard_base: Option<ProxyProfile>,
    routing_profile: Option<RoutingProfile>,
    routing: RoutingRules,
    block_quic: Option<bool>,
    force_family_resolve: Option<bool>,
    chain_via_dialer_proxy: bool,
    direct_via_base: bool,
    bypass_lan: Option<bool>,
    second_profile: Option<ProxyProfile>,
    warp_relay: Option<WarpRelayDto>,
    keep_flow_on_chain: bool,
    fake_dns_spec: Option<FakeDnsSpec>,
    handshake_timeout_sec: Option<i32>,
}

impl From<XrayOptionsDto> for XrayOptions {
    fn from(d: XrayOptionsDto) -> Self {
        let def = XrayOptions::default();
        Self {
            listen_port: d.listen_port.unwrap_or(def.listen_port),
            listen_host: d.listen_host.unwrap_or(def.listen_host),
            socks_username: d.socks_username,
            socks_password: d.socks_password,
            olcrtc_chain_port: d.olcrtc_chain_port,
            olcrtc_chain_user: d.olcrtc_chain_user,
            olcrtc_chain_pass: d.olcrtc_chain_pass,
            log_level: d.log_level.unwrap_or(def.log_level),
            traffic: d.traffic,
            wireguard_base: d.wireguard_base,
            routing_profile: d.routing_profile,
            routing: d.routing,
            block_quic: d.block_quic.unwrap_or(def.block_quic),
            force_family_resolve: d.force_family_resolve.unwrap_or(def.force_family_resolve),
            chain_via_dialer_proxy: d.chain_via_dialer_proxy,
            direct_via_base: d.direct_via_base,
            bypass_lan: d.bypass_lan.unwrap_or(def.bypass_lan),
            second_profile: d.second_profile,
            warp_relay: d.warp_relay.map(Into::into),
            keep_flow_on_chain: d.keep_flow_on_chain,
            fake_dns_spec: d.fake_dns_spec,
            handshake_timeout_sec: d.handshake_timeout_sec,
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
struct RawXrayOptionsDto {
    listen_port: i32,
    listen_host: Option<String>,
    socks_username: String,
    socks_password: String,
    routing_profile: Option<RoutingProfile>,
    fake_dns_enabled: bool,
    strip_geo_selectors: bool,
    force_ipv4: bool,
    second_profile: Option<ProxyProfile>,
    warp_chain_port: Option<i32>,
    warp_exit_port: Option<i32>,
    warp_relay: Option<WarpRelayDto>,
}

impl From<RawXrayOptionsDto> for RawOptions {
    fn from(d: RawXrayOptionsDto) -> Self {
        let mut o = RawOptions::new(d.listen_port);
        if let Some(h) = d.listen_host {
            o.listen_host = h;
        }
        o.socks_username = d.socks_username;
        o.socks_password = d.socks_password;
        o.routing_profile = d.routing_profile;
        o.fake_dns_enabled = d.fake_dns_enabled;
        o.strip_geo_selectors = d.strip_geo_selectors;
        o.force_ipv4 = d.force_ipv4;
        o.second_profile = d.second_profile;
        o.warp_chain_port = d.warp_chain_port;
        o.warp_exit_port = d.warp_exit_port;
        o.warp_relay = d.warp_relay.map(Into::into);
        o
    }
}

/// Builds a sing-box JSON config from `ProxyProfile` JSON and `SingBoxOptionsDto` JSON.
#[uniffi::export]
pub fn build_singbox_config_json(profile_json: String, options_json: String) -> Result<String, FfiError> {
    let profile: ProxyProfile = from_json("ProxyProfile", &profile_json)?;
    let options: SingBoxOptionsDto = from_json("SingBoxOptions", &options_json)?;
    singbox_config::build(&profile, &options.into()).map_err(|e| FfiError::Invalid(e.to_string()))
}

/// Builds an Xray-core JSON config from `ProxyProfile` JSON and `XrayOptionsDto` JSON.
#[uniffi::export]
pub fn build_xray_config_json(profile_json: String, options_json: String) -> Result<String, FfiError> {
    let profile: ProxyProfile = from_json("ProxyProfile", &profile_json)?;
    let options: XrayOptionsDto = from_json("XrayOptions", &options_json)?;
    Ok(xray_config::build(&profile, &options.into()))
}

/// Prepares a verbatim user Xray-core JSON config from `RawXrayOptionsDto` JSON.
#[uniffi::export]
pub fn prepare_raw_xray_json(raw_config_json: String, options_json: String) -> Result<String, FfiError> {
    let options: RawXrayOptionsDto = from_json("RawXrayOptions", &options_json)?;
    Ok(xray_config::prepare_raw(&raw_config_json, &options.into()))
}
