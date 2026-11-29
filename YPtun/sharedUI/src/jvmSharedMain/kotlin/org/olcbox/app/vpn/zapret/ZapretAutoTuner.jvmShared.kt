package org.olcbox.app.vpn.zapret

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.olcbox.app.data.model.ZapretConfig

actual suspend fun probeZapretAltStrategies(
    config: ZapretConfig,
    forceRefresh: Boolean,
): ZapretAutoTuneResult {
    val norm = config.normalized()
    var adminMissing = false
    if (ZapretProbePlatform.needsAdminForRootProbe(norm)) {
        if (ZapretProbePlatform.requestAdminRelaunch()) {
            return ZapretAutoTuneResult(
                selectedStrategy = norm.strategy,
                resolvedConfig = norm,
                probes = emptyList(),
                adminRequired = true,
            )
        }
        adminMissing = true
    }
    val res = ZapretProbePlatform.withProbeEnvironment(norm) { rootActive ->
        withContext(Dispatchers.IO) {
            ZapretSocksServer.probeAltStrategies(
                baseConfig = norm.copy(rootMode = rootActive),
                forceRefresh = forceRefresh,
                protectSocket = ZapretProbePlatform::protectTcp,
                protectDatagram = ZapretProbePlatform::protectUdp,
                log = ZapretProbePlatform::log,
            )
        }
    }
    return if (adminMissing && res.probes.none { it.succeeded }) {
        res.copy(adminRequired = true)
    } else {
        res
    }
}
