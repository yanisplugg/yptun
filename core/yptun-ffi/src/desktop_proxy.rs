//! UniFFI bindings for YPtun's Windows system-proxy registry logic (`yptun_core::desktop_proxy`).

use yptun_core::desktop_proxy as dp;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WinProxyState {
    pub proxy_enable: Option<String>,
    pub proxy_server: Option<String>,
    pub proxy_override: Option<String>,
    pub auto_config_url: Option<String>,
}

impl From<WinProxyState> for dp::WindowsProxyState {
    fn from(s: WinProxyState) -> Self {
        Self {
            proxy_enable: s.proxy_enable,
            proxy_server: s.proxy_server,
            proxy_override: s.proxy_override,
            auto_config_url: s.auto_config_url,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WinRegistryEditKind {
    SetString,
    SetDword,
    Delete,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WinRegistryEdit {
    pub kind: WinRegistryEditKind,
    pub name: String,
    pub string_value: Option<String>,
    pub dword_value: Option<i32>,
}

fn convert_edit(e: dp::RegistryEdit) -> WinRegistryEdit {
    match e {
        dp::RegistryEdit::SetString { name, value } => WinRegistryEdit {
            kind: WinRegistryEditKind::SetString,
            name,
            string_value: Some(value),
            dword_value: None,
        },
        dp::RegistryEdit::SetDword { name, value } => WinRegistryEdit {
            kind: WinRegistryEditKind::SetDword,
            name,
            string_value: None,
            dword_value: Some(value),
        },
        dp::RegistryEdit::Delete { name } => WinRegistryEdit {
            kind: WinRegistryEditKind::Delete,
            name,
            string_value: None,
            dword_value: None,
        },
    }
}

#[uniffi::export]
pub fn win_proxy_registry_key() -> String {
    dp::REGISTRY_KEY.to_string()
}

#[uniffi::export]
pub fn win_proxy_bypass() -> String {
    dp::PROXY_BYPASS.to_string()
}

#[uniffi::export]
pub fn win_proxy_enable_http_edits(host_port: String) -> Vec<WinRegistryEdit> {
    dp::enable_http_edits(&host_port).into_iter().map(convert_edit).collect()
}

#[uniffi::export]
pub fn win_proxy_restore_edits(state: WinProxyState) -> Vec<WinRegistryEdit> {
    dp::restore_edits(&state.into()).into_iter().map(convert_edit).collect()
}

#[uniffi::export]
pub fn win_proxy_looks_like_ours(state: WinProxyState) -> bool {
    dp::WindowsProxyState::from(state).looks_like_ours()
}
