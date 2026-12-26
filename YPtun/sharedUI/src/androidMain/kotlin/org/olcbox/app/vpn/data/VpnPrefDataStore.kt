package org.olcbox.app.vpn.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

val Context.vpnPrefDataStore: DataStore<Preferences> by preferencesDataStore(name = "vpn_preferences")
val KEY_IS_VPN_CONFIG_READY = booleanPreferencesKey("is_vpn_config_ready")
val KEY_VPN_CONFIG_PATH = stringPreferencesKey("vpn_config_path")
val KEY_ANDROID_CONNECTION_MODE = stringPreferencesKey("android_connection_mode")
val KEY_ANDROID_SOCKS_HOST = stringPreferencesKey("android_socks_host")
val KEY_ANDROID_SOCKS_PORT = intPreferencesKey("android_socks_port")
val KEY_ANDROID_SOCKS_USERNAME = stringPreferencesKey("android_socks_username")
val KEY_ANDROID_SOCKS_USERNAME_INITIALIZED = booleanPreferencesKey("android_socks_username_initialized")
val KEY_ANDROID_SOCKS_PASSWORD = stringPreferencesKey("android_socks_password")
val KEY_ANDROID_SPLIT_TUNNEL_MODE = stringPreferencesKey("android_split_tunnel_mode")
val KEY_ANDROID_SPLIT_TUNNEL_PROXY_APPS = stringSetPreferencesKey("android_split_tunnel_proxy_apps")
val KEY_ANDROID_SPLIT_TUNNEL_BYPASS_APPS = stringSetPreferencesKey("android_split_tunnel_bypass_apps")
val KEY_ANDROID_DYNAMIC_THEME = booleanPreferencesKey("android_dynamic_theme")
val KEY_ANDROID_LIGHT_THEME = booleanPreferencesKey("android_light_theme")
val KEY_ANDROID_COLORED_PING = booleanPreferencesKey("colored_ping_by_latency")
val KEY_ANDROID_ANIMATED_GLOW = booleanPreferencesKey("animated_connect_glow")
val KEY_ANDROID_NEW_YEAR_THEME = booleanPreferencesKey("new_year_theme")
val KEY_ANDROID_ROUTING = stringPreferencesKey("android_routing_json")
val KEY_ANDROID_ROUTING_PROFILES = stringPreferencesKey("android_routing_profiles_json")
val KEY_ANDROID_TRAFFIC = stringPreferencesKey("android_traffic_json")
val KEY_ANDROID_APP_BEHAVIOR = stringPreferencesKey("android_app_behavior_json")
/**
 * Wall-clock epoch-ms when the live VPN session became connected. Persisted (not just in-memory)
 * so the on-screen connection timer survives the process being killed when the app is swiped out
 * of recents while the foreground VPN service keeps running / is auto-restarted (START_REDELIVER_INTENT).
 * Cleared only on an explicit user connect/stop, never on the auto-restart path.
 */
val KEY_ANDROID_CONNECTED_SINCE = longPreferencesKey("android_connected_since_ms")
val KEY_ANDROID_LANGUAGE = stringPreferencesKey("android_language")
val KEY_ANDROID_ACCENT_COLOR = longPreferencesKey("android_accent_color")
val KEY_ANDROID_TEXT_COLOR = longPreferencesKey("android_text_color")
val KEY_ANDROID_BG_COLOR = longPreferencesKey("android_bg_color")
