//! Engine plan: what a location needs to run on a platform, as typed records.

use yptun_core::engine::plan::{self, CoreInputs, Platform, PlatformCaps, Step};
use yptun_core::location::LocationConfig;
use yptun_core::model::ProxyProfile;
use yptun_core::routing::{RoutingProfile, TrafficSettings};

use crate::{from_json, CoreKind, FfiError};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TargetPlatform {
    Android,
    Ios,
    MacOs,
    Desktop,
}

impl From<TargetPlatform> for Platform {
    fn from(p: TargetPlatform) -> Self {
        match p {
            TargetPlatform::Android => Self::Android,
            TargetPlatform::Ios => Self::Ios,
            TargetPlatform::MacOs => Self::MacOs,
            TargetPlatform::Desktop => Self::Desktop,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum StepKind {
    OlcRtc,
    AmneziaWg,
    TrustTunnel,
    VkTurn,
    MasterDns,
    OpenFlux,
    Snolc,
    Zapret,
    ProxyCore,
}

/// One runtime to start. upstream_port is set only for ProxyCore (the local hop it dials).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlanStep {
    pub kind: StepKind,
    pub port: i32,
    pub upstream_port: Option<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlanTopology {
    pub socks_port: i32,
    /// Start order.
    pub steps: Vec<PlanStep>,
    /// Reverse start order.
    pub stop_order: Vec<PlanStep>,
    pub uses_proxy_core: bool,
}

fn step(s: &Step) -> PlanStep {
    let (kind, upstream_port) = match s {
        Step::OlcRtc { .. } => (StepKind::OlcRtc, None),
        Step::AmneziaWg { .. } => (StepKind::AmneziaWg, None),
        Step::TrustTunnel { .. } => (StepKind::TrustTunnel, None),
        Step::VkTurn { .. } => (StepKind::VkTurn, None),
        Step::MasterDns { .. } => (StepKind::MasterDns, None),
        Step::OpenFlux { .. } => (StepKind::OpenFlux, None),
        Step::Snolc { .. } => (StepKind::Snolc, None),
        Step::Zapret { .. } => (StepKind::Zapret, None),
        Step::ProxyCore { upstream_port, .. } => (StepKind::ProxyCore, *upstream_port),
    };
    PlanStep { kind, port: s.port(), upstream_port }
}

fn caps(platform: TargetPlatform) -> PlatformCaps {
    PlatformCaps::for_platform(platform.into())
}

fn location(location_json: &str) -> Result<LocationConfig, FfiError> {
    Ok(from_json::<LocationConfig>("LocationConfig", location_json)?.normalized())
}

/// Ok when the location can run on the platform; Unsupported(message) otherwise.
#[uniffi::export]
pub fn plan_check_supported(location_json: String, platform: TargetPlatform) -> Result<(), FfiError> {
    let l = location(&location_json)?;
    plan::check_supported(&l, &caps(platform)).map_err(|e| FfiError::Unsupported(e.message()))
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CoreChoiceResult {
    pub core: CoreKind,
    pub log_line: Option<String>,
}

/// Runs `engine::plan::choose_core` for Android/Desktop controllers.
#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn plan_choose_core_json(
    location_json: String,
    profile_json: String,
    second_profile_json: Option<String>,
    routing_profile_json: Option<String>,
    traffic_json: String,
    global_core: CoreKind,
    platform: TargetPlatform,
    geo_available: bool,
) -> Result<CoreChoiceResult, FfiError> {
    let loc: LocationConfig = from_json("LocationConfig", &location_json)?;
    let profile: ProxyProfile = from_json("ProxyProfile", &profile_json)?;
    let second: Option<ProxyProfile> = second_profile_json
        .as_deref()
        .map(|j| from_json("ProxyProfile", j))
        .transpose()?;
    let routing: Option<RoutingProfile> = routing_profile_json
        .as_deref()
        .map(|j| from_json("RoutingProfile", j))
        .transpose()?;
    let traffic: TrafficSettings = from_json("TrafficSettings", &traffic_json)?;
    let c = caps(platform);
    let choice = plan::choose_core(
        &CoreInputs {
            location: &loc,
            profile: &profile,
            second: second.as_ref(),
            routing_profile: routing.as_ref(),
            traffic: &traffic,
            global_core: global_core.into(),
            caps: &c,
        },
        || geo_available,
    );
    Ok(CoreChoiceResult {
        core: choice.core.into(),
        log_line: choice.reason.log_line(&profile),
    })
}

/// True when sing-box must block QUIC for this profile (false for UDP/QUIC-native protocols).
#[uniffi::export]
pub fn plan_singbox_blocks_quic(profile_json: String) -> Result<bool, FfiError> {
    let profile: ProxyProfile = from_json("ProxyProfile", &profile_json)?;
    Ok(plan::singbox_blocks_quic(&profile))
}

/// True when the protocol kind always requires sing-box.
#[uniffi::export]
pub fn plan_forces_singbox(kind: String) -> bool {
    plan::forces_singbox(&kind)
}

#[uniffi::export]
pub fn plan_topology(location_json: String, socks_port: i32, platform: TargetPlatform) -> Result<PlanTopology, FfiError> {
    let l = location(&location_json)?;
    let t = plan::topology(&l, socks_port, &caps(platform)).map_err(|e| FfiError::Unsupported(e.message()))?;
    Ok(PlanTopology {
        socks_port: t.ports.socks,
        steps: t.steps.iter().map(step).collect(),
        stop_order: t.stop_order().iter().map(step).collect(),
        uses_proxy_core: t.uses_proxy_core(),
    })
}
