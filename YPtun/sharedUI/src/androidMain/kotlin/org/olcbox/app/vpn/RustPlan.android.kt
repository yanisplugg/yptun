package org.olcbox.app.vpn

import kotlinx.serialization.json.Json
import org.olcbox.app.core.CoreKind
import org.olcbox.app.core.TargetPlatform
import org.olcbox.app.core.planChooseCoreJson
import org.olcbox.app.core.planForcesSingbox
import org.olcbox.app.core.planSingboxBlocksQuic
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.data.model.TrafficSettings

internal actual object RustPlan {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    actual fun chooseCore(
        location: LocationConfig,
        profile: ProxyProfile,
        secondProfile: ProxyProfile?,
        routingProfile: RoutingProfile?,
        traffic: TrafficSettings,
        globalCore: ProxyCore,
        geoAvailable: Boolean,
    ): Pair<ProxyCore, String?>? = runCatching {
        val coreKind = when (globalCore) {
            ProxyCore.Auto -> CoreKind.AUTO
            ProxyCore.SingBox -> CoreKind.SING_BOX
            ProxyCore.Xray -> CoreKind.XRAY
        }
        val res = planChooseCoreJson(
            locationJson = json.encodeToString(LocationConfig.serializer(), location),
            profileJson = json.encodeToString(ProxyProfile.serializer(), profile),
            secondProfileJson = secondProfile?.let { json.encodeToString(ProxyProfile.serializer(), it) },
            routingProfileJson = routingProfile?.let { json.encodeToString(RoutingProfile.serializer(), it) },
            trafficJson = json.encodeToString(TrafficSettings.serializer(), traffic),
            globalCore = coreKind,
            platform = TargetPlatform.ANDROID,
            geoAvailable = geoAvailable,
        )
        val core = when (res.core) {
            CoreKind.XRAY -> ProxyCore.Xray
            CoreKind.SING_BOX -> ProxyCore.SingBox
            CoreKind.AUTO -> ProxyCore.Auto
        }
        core to res.logLine
    }.getOrNull()

    actual fun singboxBlocksQuic(profile: ProxyProfile): Boolean? =
        runCatching { planSingboxBlocksQuic(json.encodeToString(ProxyProfile.serializer(), profile)) }.getOrNull()

    actual fun forcesSingBox(type: String): Boolean? =
        runCatching { planForcesSingbox(type) }.getOrNull()
}
