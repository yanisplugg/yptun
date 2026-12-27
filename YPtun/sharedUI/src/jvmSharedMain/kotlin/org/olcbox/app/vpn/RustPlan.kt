package org.olcbox.app.vpn

import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.data.model.TrafficSettings

/**
 * Thin KMP bridge from `jvmSharedMain` (Android + Desktop) to Rust `yptun-ffi` engine planning
 * (`yptun_core::engine::plan`). Returns `null` on any error so callers fall back cleanly to Kotlin.
 */
internal expect object RustPlan {
    fun chooseCore(
        location: LocationConfig,
        profile: ProxyProfile,
        secondProfile: ProxyProfile?,
        routingProfile: RoutingProfile?,
        traffic: TrafficSettings,
        globalCore: ProxyCore,
        geoAvailable: Boolean,
    ): Pair<ProxyCore, String?>?

    fun singboxBlocksQuic(profile: ProxyProfile): Boolean?
    fun forcesSingBox(type: String): Boolean?
}
