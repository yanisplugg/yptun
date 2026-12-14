package org.olcbox.app.ui.features.locations

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.olcbox.app.data.importer.AwgIniEditor
import org.olcbox.app.data.importer.ShareLinkParser
import org.olcbox.app.data.importer.VkTurnComposer
import org.olcbox.app.data.importer.VkTurnDraft
import org.olcbox.app.data.model.AdvancedCoreConfig
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.ExtraRoom
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.LocationMetadata
import org.olcbox.app.data.model.LocationViewIndex
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.SubscriptionMetadata
import org.olcbox.app.data.model.MasterDnsConfig
import org.olcbox.app.data.model.OpenFluxConfig
import org.olcbox.app.data.model.SnolcConfig
import org.olcbox.app.data.model.ZapretConfig
import org.olcbox.app.vpn.zapret.ZapretAltProbeResult
import org.olcbox.app.vpn.zapret.probeZapretAltStrategies
import org.olcbox.app.data.model.WarpMode
import org.olcbox.app.data.model.WarpProtocol
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.data.repository.LocationsRepository
import org.olcbox.app.data.share.ShareLinkComposer
import org.olcbox.app.data.share.YptunInboundCodec

/**
 * @Immutable: instances are never mutated in place (a new one is built on every change), so Compose
 * can treat it as a stable parameter and skip recomposing an unchanged [LocationRow] — important so a
 * ping update only recomposes the rows whose ping actually changed, not the whole list.
 */
@androidx.compose.runtime.Immutable
data class LocationItem(
    val storageId: String,
    val fullName: String,
    val config: LocationConfig? = null,
    val subscriptionUrl: String? = null,
    val metadata: LocationMetadata? = null
)

sealed class PingsState {
    object Idle : PingsState()

    data class Loading(
        val lastPings: Map<String, Int?>? = null,
        val currentPings: Map<String, Int?> = emptyMap(),
        val pendingLocationIds: Set<String> = emptySet(),
        /** Servers of the whole pass that are done / the pass's size (all groups pinged at once together). */
        val completed: Int = 0,
        val total: Int = 0,
        /** The pass is paused: servers in flight finish, no new one starts until [LocationViewModel.resumePings]. */
        val paused: Boolean = false,
        /** Estimated seconds to the end of the pass; null while paused or before there are enough samples. */
        val etaSeconds: Int? = null
    ) : PingsState()

    data class Success(
        val pings: Map<String, Int?>
    ) : PingsState()

    data class Error(
        val message: String,
        val lastPings: Map<String, Int?>? = null
    ) : PingsState()
}

class LocationViewModel(
    private val locationsRepository: LocationsRepository,
) : ViewModel() {

    var locations = mutableStateListOf<LocationItem>()
        private set

    var selectedLocationId by mutableStateOf<String?>(null)
        private set

    /**
     * False until the first [loadLocations] completes. Lets the UI avoid flashing the empty
     * "add your first config" card during the initial async load (locations start as an empty list).
     */
    var hasLoadedLocations by mutableStateOf(false)
        private set

    var pingsState by mutableStateOf<PingsState>(PingsState.Idle)
        private set

    /**
     * Invoked when a ping pass completes, with the latest results — including failed/unreachable
     * locations (value `null`), so the host can persist the offline state too, not just the
     * successful ones (see [AppBehaviorSettings.savePingResults]).
     */
    var onPingsCompleted: ((Map<String, Int?>) -> Unit)? = null

    private val activePingJobs = mutableMapOf<String, Job>()

    // Pause / progress of the running ping pass (every group pinged together is one pass).
    private val pingPaused = MutableStateFlow(false)
    private var passTotal = 0
    private var passDone = 0
    private var passStartMs = 0L
    private var pausedAccumMs = 0L
    private var pausedSinceMs = 0L
    private fun nowMs() = kotlin.time.Clock.System.now().toEpochMilliseconds()
    // Source-of-truth ping map during a refresh pass. Each completion updates this in place (O(1))
    // instead of copying the whole map; the UI state is then refreshed on a throttled cadence (see
    // [schedulePingEmit]) so 300+ completions no longer trigger 300 full-list recompositions + 300
    // whole-map copies (the O(n²) "ping lag with many inbounds" bug). All mutations happen on the
    // main dispatcher (viewModelScope), so no locking is needed.
    private val livePings = mutableMapOf<String, Int?>()
    private var pingEmitJob: Job? = null
    private var loadLocationsJob: Job? = null
    private var loadLocationsRequest = 0
    private val providerDrafts = mutableMapOf<String, ProviderDraft>()

    var editingConfig by mutableStateOf(LocationConfig())
    var editingName by mutableStateOf("")
    var editingId by mutableStateOf<String?>(null)
    /** The edited location comes from an encrypted subscription: its settings are not shown at all. */
    val editingLocked: Boolean
        get() = editingId?.let { id -> locations.find { it.storageId == id }?.metadata?.locked } == true
    var editingSubscriptionUrl by mutableStateOf<String?>(null)
        private set
    var editingSubscriptionIntervalHours by mutableStateOf(SubscriptionMetadata.DEFAULT_UPDATE_INTERVAL_HOURS.toString())
        private set
    var editingServiceProvider by mutableStateOf(LocationConfig.DEFAULT_BYPASS_PROVIDER)
        private set

    var isSaving by mutableStateOf(false)
        private set

    var nameError by mutableStateOf<String?>(null)
        private set

    var serverError by mutableStateOf<String?>(null)
        private set

    var keyError by mutableStateOf<String?>(null)
        private set

    /** Pasted proxy share link / raw sing-box outbound for Standard/Chain engines. */
    var editingProxyLink by mutableStateOf("")
        private set

    /** Editable VK-TURN (freeturn + WireGuard) fields for the [EngineType.VkTurn] engine. */
    var editingVkTurn by mutableStateOf(VkTurnDraft())
        private set

    /** Editable MasterDNS (DNS tunnel) fields for the [EngineType.MasterDns] engine. */
    var editingMasterDns by mutableStateOf(MasterDnsConfig.defaultForNewLocation())
        private set

    /** Editable OpenFlux fields for the [EngineType.OpenFlux] engine. */
    var editingOpenFlux by mutableStateOf(OpenFluxConfig())

    /** Editable snolc fields for the [EngineType.Snolc] engine. */
    var editingSnolc by mutableStateOf(SnolcConfig())
        private set

    /** Editable Zapret DPI-bypass settings for the [EngineType.Zapret] engine. */
    var editingZapret by mutableStateOf(ZapretConfig())
        private set

    var zapretAutoTuning by mutableStateOf(false)
        private set
    var zapretProbeResults by mutableStateOf<List<ZapretAltProbeResult>>(emptyList())
        private set
    var zapretLastAutoPicked by mutableStateOf<String?>(null)
        private set

    var proxyError by mutableStateOf<String?>(null)
        private set

    /** Pasted link for the optional SECOND (cascade) proxy, chained on top of the main proxy. */
    var editingProxy2Link by mutableStateOf("")
        private set

    var proxy2Error by mutableStateOf<String?>(null)
        private set

    private val olcrtcFieldsValid: Boolean
        get() = serverError == null && keyError == null &&
                editingConfig.id.isNotBlank() && editingConfig.key.isNotBlank()

    /**
     * The freeturn peer + WireGuard keys needed to reach the tunnel. The per-client VK call link
     * is filled in separately and is not required to save (see [LocationConfig.isStorable]).
     */
    private val vkTurnFieldsValid: Boolean
        get() = with(editingVkTurn) {
            // WDTT core connects PURELY by the wdtt-server IP[:port] (+ a local listener); there is no
            // freeturn peer and no user-entered WireGuard keys (the WG config is fetched from the server
            // at runtime), so it gates on the wdtt-server address instead.
            if (core.equals(VkTurnConfig.CORE_WDTT, ignoreCase = true)) {
                return@with wdttPeer.isNotBlank() &&
                    (listenPort.trim().toIntOrNull() ?: 0) in 1..65535
            }
            // csqtt, same: the server IP[:port] is the only thing to enter.
            if (core.equals(VkTurnConfig.CORE_CSQTT, ignoreCase = true)) {
                return@with csqttPeer.isNotBlank() &&
                    (listenPort.trim().toIntOrNull() ?: 0) in 1..65535
            }
            if (core.equals(VkTurnConfig.CORE_TURNABLE, ignoreCase = true)) {
                val config = turnableConfig.trim()
                val configOk = config.startsWith("turnable://", ignoreCase = true) ||
                    (config.startsWith("{") && config.endsWith("}"))
                return@with configOk &&
                    (listenPort.trim().toIntOrNull() ?: 0) in 1..65535 &&
                    wgPrivateKey.isNotBlank() && wgPeerPublicKey.isNotBlank() && wgAddress.isNotBlank()
            }
            val peerOk = peerHost.isNotBlank() &&
                (peerPort.trim().toIntOrNull() ?: 0) in 1..65535 &&
                (listenPort.trim().toIntOrNull() ?: 0) in 1..65535
            val exitOk = when (outbound) {
                // A proxy exit only needs a parseable share link; WG keys are unused.
                VkTurnConfig.OUTBOUND_PROXY ->
                    ShareLinkParser.parse(outboundProxyLink.trim())?.isComplete() == true
                // WireGuard / AmneziaWG need the client keypair + tunnel address.
                else -> wgPrivateKey.isNotBlank() && wgPeerPublicKey.isNotBlank() && wgAddress.isNotBlank()
            }
            peerOk && exitOk
        }

    /** MasterDNS needs a tunnel domain, server public key and a DNS resolver. */
    private val masterDnsFieldsValid: Boolean
        get() = editingMasterDns.isComplete()

    val isFormValid: Boolean
        get() = nameError == null && editingName.isNotBlank() && when (editingConfig.engine) {
            EngineType.Stealth -> olcrtcFieldsValid
            // The main proxy is always the primary outbound, so it must be valid. The optional second
            // (cascade) proxy is either parsed-and-complete or null, so it never blocks saving.
            EngineType.Standard -> editingConfig.proxy?.isComplete() == true && wireguardConfigUsable
            EngineType.Chain -> editingConfig.proxy?.isComplete() == true && olcrtcFieldsValid
            EngineType.VkTurn -> vkTurnFieldsValid
            EngineType.MasterDns -> masterDnsFieldsValid
            EngineType.OpenFlux -> editingOpenFlux.isComplete()
            EngineType.Snolc -> editingSnolc.isComplete()
            EngineType.Zapret -> true
        }

    init {
        seedFromViewIndexThenLoad()
        viewModelScope.launch {
            locationsRepository.changes
                .drop(1)
                .collect {
                    loadLocations()
                }
        }
    }

    /**
     * Paints the list INSTANTLY on a cold start: first reads the tiny [LocationViewIndex] (names +
     * metadata only — decodes in a few ms) and shows it, then kicks off the authoritative full decode
     * which swaps in the real configs (needed for pinging/connecting). The index items carry a
     * display-only [LocationConfig] (no proxy/key), so they render the row label/engine but are not
     * "complete" — pings stay idle for them until the full load replaces them a moment later.
     *
     * The seed is skipped if the full load has already populated the list (e.g. no index yet), so the
     * authoritative data is never overwritten by a stale index.
     */
    private fun seedFromViewIndexThenLoad() {
        viewModelScope.launch {
            val index = withContext(Dispatchers.IO) {
                runCatching { locationsRepository.getViewIndex() }.getOrNull()
            }
            if (index != null && !hasLoadedLocations && locations.isEmpty()) {
                locations.clear()
                locations.addAll(index.items.map { it.toDisplayLocationItem() })
                selectedLocationId = index.activeLocationId
                    ?: index.items.firstOrNull()?.storageId
                hasLoadedLocations = true
            }
            loadLocations()
        }
    }

    /** Builds a display-only [LocationItem] from a view-index entry (no connection payload). */
    private fun LocationViewIndex.Item.toDisplayLocationItem(): LocationItem = LocationItem(
        storageId = storageId,
        fullName = name,
        config = LocationConfig(
            name = name,
            description = description,
            engine = engine,
            bypassProvider = authProvider,
            transport = transport,
            // Display-only proxy stub (type + server) so the subtitle reads "VLESS · host" on the
            // seed instead of a bare "Proxy". Not connect-complete — the real payload swaps in on load.
            proxy = if (proxyType.isNotBlank() || proxyServer.isNotBlank()) {
                ProxyProfile(type = proxyType.ifBlank { ProxyProfile.TYPE_VLESS }, server = proxyServer)
            } else null
        ),
        subscriptionUrl = subscriptionUrl,
        metadata = metadata
    )

    fun loadLocations(onComplete: () -> Unit = {}) {
        val requestId = ++loadLocationsRequest
        loadLocationsJob?.cancel()
        loadLocationsJob = viewModelScope.launch {
            // Fetch + parse + map OFF the main thread: with 300+ saved configs the bundle decode and
            // per-entry displayName() parsing froze the UI for seconds on app open (the "configs load
            // slowly" bug). Only the snapshotStateList mutation below must run on the main thread.
            val (nextLocations, currentSelectedId) = withContext(Dispatchers.IO) {
                val bundle = locationsRepository.getBundle()
                val mapped = bundle.locations.map { entry ->
                    val normalized = entry.location
                    LocationItem(
                        storageId = entry.storageId,
                        fullName = normalized.displayName(),
                        config = normalized,
                        subscriptionUrl = entry.subscriptionUrl,
                        metadata = entry.metadata
                    )
                }
                mapped to bundle.activeLocationId
            }

            if (requestId != loadLocationsRequest) return@launch

            locations.clear()
            locations.addAll(nextLocations)
            hasLoadedLocations = true

            val nextSelectedId = if (
                nextLocations.isNotEmpty() &&
                (
                        currentSelectedId.isNullOrBlank() ||
                                nextLocations.none { it.storageId == currentSelectedId }
                        )
            ) {
                nextLocations.firstOrNull()?.storageId
            } else {
                currentSelectedId
            }
            if (
                nextSelectedId != currentSelectedId &&
                nextLocations.any { it.storageId == nextSelectedId }
            ) {
                locationsRepository.setActiveLocationId(nextSelectedId)
            }

            if (requestId != loadLocationsRequest) return@launch

            selectedLocationId = nextSelectedId
            onComplete()
        }
    }

    fun selectLocation(id: String, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            locationsRepository.setActiveLocationId(id)
            selectedLocationId = id
            onComplete()
        }
    }

    fun refreshPings(
        targetLocationIds: List<String>? = null,
        parallelism: Int = LOCATION_PING_PARALLELISM,
        budgetMs: Long = LOCATION_PING_TIMEOUT_MS,
        performPing: suspend (LocationConfig) -> Long?,
        onComplete: (onlineCount: Int, totalCount: Int) -> Unit = { _, _ -> },
        onError: (String) -> Unit = {}
    ) {
        // Probe up to [parallelism] locations at once (the ping-speed knob). A fresh semaphore per pass
        // so a changed setting takes effect immediately.
        val semaphore = Semaphore(
            parallelism.coerceIn(1, org.olcbox.app.data.model.AppBehaviorSettings.MAX_PING_PARALLELISM)
        )
        val previousPings = currentPingsSnapshot()
        // Seed the live map with prior results so a targeted refresh doesn't drop other groups' pings.
        livePings.clear()
        livePings.putAll(previousPings)
        val locationsSnapshot = locations.toList()

        val pingableLocations = locationsSnapshot
            .filter { location ->
                location.config?.isComplete() == true &&
                        (targetLocationIds == null || targetLocationIds.contains(location.storageId))
            }
            .filterNot { location ->
                activePingJobs.containsKey(location.storageId)
            }

        if (locationsSnapshot.isEmpty()) {
            if (activePingJobs.isEmpty()) {
                pingsState = PingsState.Success(emptyMap())
            }
            onComplete(0, 0)
            return
        }

        if (pingableLocations.isEmpty()) {
            emitPingState(previousPings)
            onComplete(0, 0)
            return
        }

        var completedForThisRequest = 0
        var onlineForThisRequest = 0
        val totalForThisRequest = pingableLocations.size
        if (activePingJobs.isEmpty()) {
            passTotal = 0
            passDone = 0
            passStartMs = nowMs()
            pausedAccumMs = 0L
            pausedSinceMs = 0L
        }
        passTotal += totalForThisRequest
        val jobsToStart = mutableListOf<Job>()

        pingableLocations.forEach { location ->
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val ping = try {
                        semaphore.withPermit {
                            // Paused: wait here, holding no ping — the ones already in flight finish on their own.
                            pingPaused.first { !it }
                            checkLocationPing(location, budgetMs, performPing)?.toInt()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }

                    livePings[location.storageId] = ping

                    activePingJobs.remove(location.storageId)

                    if (ping != null) {
                        onlineForThisRequest++
                    }

                    completedForThisRequest++
                    passDone++

                    if (completedForThisRequest == totalForThisRequest) {
                        // Final result of this pass: emit immediately (and cancel any pending throttle).
                        flushPingState()
                        onComplete(onlineForThisRequest, totalForThisRequest)
                    } else {
                        schedulePingEmit()
                    }
                } catch (e: CancellationException) {
                    activePingJobs.remove(location.storageId)
                    emitPingState()
                    throw e
                } catch (e: Exception) {
                    activePingJobs.remove(location.storageId)

                    val message = e.message ?: "HTTP ping failed"
                    onError(message)

                    emitPingState()
                }
            }

            activePingJobs[location.storageId] = job
            jobsToStart.add(job)
        }

        emitPingState(previousPings)
        jobsToStart.forEach { it.start() }
    }

    private fun currentPingsSnapshot(): Map<String, Int?> {
        return when (val state = pingsState) {
            PingsState.Idle -> emptyMap()

            is PingsState.Loading -> {
                state.currentPings.ifEmpty {
                    state.lastPings.orEmpty()
                }
            }

            is PingsState.Success -> {
                state.pings
            }

            is PingsState.Error -> {
                state.lastPings.orEmpty()
            }
        }
    }

    private fun emitPingState(
        pings: Map<String, Int?> = livePings.toMap()
    ) {
        val pendingIds = activePingJobs.keys.toSet()

        pingsState = if (pendingIds.isEmpty()) {
            pingPaused.value = false
            pausedSinceMs = 0L
            PingsState.Success(pings)
        } else {
            PingsState.Loading(
                lastPings = pings,
                currentPings = pings,
                pendingLocationIds = pendingIds,
                completed = passDone.coerceAtMost(passTotal),
                total = passTotal.coerceAtLeast(pendingIds.size),
                paused = pingPaused.value,
                etaSeconds = pingEtaSeconds()
            )
        }
    }

    /** Seconds to the end of the pass at the pace so far (time spent paused does not count); null if unknown. */
    private fun pingEtaSeconds(): Int? {
        if (pingPaused.value || passDone < PING_ETA_MIN_SAMPLES) return null
        val activeMs = nowMs() - passStartMs - pausedAccumMs
        if (activeMs <= 0L) return null
        val remaining = (passTotal - passDone).coerceAtLeast(0)
        return (activeMs.toDouble() / passDone * remaining / 1000.0).toInt()
    }

    /** Holds the running ping pass: pings in flight finish, no new one starts until [resumePings]. */
    fun pausePings() {
        if (activePingJobs.isEmpty() || pingPaused.value) return
        pausedSinceMs = nowMs()
        pingPaused.value = true
        emitPingState()
    }

    fun resumePings() {
        if (!pingPaused.value) return
        pausedAccumMs += nowMs() - pausedSinceMs
        pausedSinceMs = 0L
        pingPaused.value = false
        emitPingState()
    }

    /**
     * Drops every ping that has not finished (results already in stay). The jobs leave the map at once, so a
     * new pass started right after (the "restart" button) is not skipped as "already running".
     */
    fun cancelPings() {
        pingPaused.value = false
        pausedSinceMs = 0L
        val jobs = activePingJobs.values.toList()
        activePingJobs.clear()
        jobs.forEach { it.cancel() }
        emitPingState()
    }

    /**
     * Coalesces frequent ping updates into at most one UI emission per [PING_EMIT_THROTTLE_MS]. While
     * a throttle window is open, additional completions just mutate [livePings]; one emission then
     * publishes the accumulated batch — turning an O(n²) recomposition storm into a steady trickle.
     */
    private fun schedulePingEmit() {
        if (pingEmitJob?.isActive == true) return
        pingEmitJob = viewModelScope.launch {
            delay(PING_EMIT_THROTTLE_MS)
            emitPingState()
        }
    }

    /** Emits the current [livePings] immediately, cancelling any pending throttled emission. */
    private fun flushPingState() {
        pingEmitJob?.cancel()
        pingEmitJob = null
        emitPingState()
        // Pass complete — hand all results (successful AND failed/null) to the host for optional persistence.
        onPingsCompleted?.invoke(livePings.toMap())
    }

    /**
     * Restores previously-saved ping results so they show on launch (until the next ping pass).
     * Values may be `null` for locations that were saved as unreachable/failed.
     */
    fun seedPings(pings: Map<String, Int?>) {
        if (pings.isEmpty()) return
        pings.forEach { (id, ms) -> livePings[id] = ms }
        if (activePingJobs.isEmpty()) {
            pingsState = PingsState.Success(livePings.toMap())
        }
    }

    private suspend fun checkLocationPing(
        location: LocationItem,
        budgetMs: Long,
        performPing: suspend (LocationConfig) -> Long?
    ): Long? {
        val config = location.config?.takeIf { it.isComplete() } ?: return null

        return withTimeoutOrNull(budgetMs) {
            repeat(LOCATION_PING_ATTEMPTS) { attempt ->
                val result = try {
                    performPing(config)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }

                if (result != null) {
                    return@withTimeoutOrNull result
                }

                if (attempt < LOCATION_PING_ATTEMPTS - 1) {
                    delay(LOCATION_PING_RETRY_DELAY_MS)
                }
            }

            null
        }
    }

    fun startEditing(id: String?) {
        nameError = null
        serverError = null
        keyError = null
        proxyError = null
        proxy2Error = null
        editingProxyLink = ""
        editingProxy2Link = ""
        isSaving = false
        providerDrafts.clear()
        wgStashedProxy = null
        wgStashedLink = ""
        awgBackup = emptyList()

        if (id == null) {
            editingId = null
            // New inbound: proxy (additional outbound) starts OFF — the proxy section stays hidden
            // until the user enables it. Existing/imported locations keep their own value (default
            // true for legacy configs saved before the field existed, so they aren't disabled).
            editingConfig = LocationConfig(proxyEnabled = false)
            editingName = ""
            editingSubscriptionUrl = null
            editingSubscriptionIntervalHours = SubscriptionMetadata.DEFAULT_UPDATE_INTERVAL_HOURS.toString()
        } else {
            val location = locations.find { it.storageId == id }
            editingId = id
            editingConfig = location?.config?.normalized() ?: LocationConfig()
            editingName = editingConfig.displayName()
            // Repopulate the proxy link fields from the stored config so the second-proxy toggle and
            // its link survive reopening/editing (otherwise the field showed blank and the cascade
            // looked disabled). These links are display-only — saving keeps editingConfig.proxy/proxy2
            // unless the user actually edits the field.
            editingProxyLink = editingConfig.proxy?.let { ShareLinkComposer.compose(it) }.orEmpty()
            editingProxy2Link = editingConfig.proxy2?.let { ShareLinkComposer.compose(it) }.orEmpty()
            editingSubscriptionUrl = location?.subscriptionUrl
            editingSubscriptionIntervalHours = (
                location?.metadata?.subscription?.updateIntervalHours
                    ?: SubscriptionMetadata.DEFAULT_UPDATE_INTERVAL_HOURS
                ).toString()
        }
        editingVkTurn = if (editingConfig.engine == EngineType.VkTurn) {
            VkTurnComposer.decompose(editingConfig.vkturn, editingConfig.proxy)
        } else {
            VkTurnDraft()
        }
        editingMasterDns = editingConfig.masterDns ?: MasterDnsConfig.defaultForNewLocation()
        editingOpenFlux = editingConfig.openFlux ?: OpenFluxConfig()
        editingSnolc = editingConfig.snolc ?: SnolcConfig()
        editingZapret = editingConfig.zapret ?: ZapretConfig()
        zapretAutoTuning = false
        zapretProbeResults = emptyList()
        zapretLastAutoPicked = null
        isVlessEngine = editingConfig.engine == EngineType.Standard &&
            editingConfig.proxy.let { it?.type == ProxyProfile.TYPE_VLESS && it.isManuallyEditableVless() }
        isSstpEngine = editingConfig.engine == EngineType.Standard &&
            editingConfig.proxy.let { it?.type == ProxyProfile.TYPE_SSTP && it.isManuallyEditableSstp() }
        isNaiveEngine = editingConfig.engine == EngineType.Standard &&
            editingConfig.proxy.let { it?.type == ProxyProfile.TYPE_NAIVE && it.isManuallyEditableNaive() }
        isHysteria2Engine = editingConfig.engine == EngineType.Standard &&
            editingConfig.proxy.let { it?.type == ProxyProfile.TYPE_HYSTERIA2 && it.isManuallyEditableHysteria2() }
        val provider = LocationConfig.normalizeProvider(editingConfig.bypassProvider)
        editingServiceProvider = if (provider == LocationConfig.PROVIDER_JITSI) {
            LocationConfig.DEFAULT_BYPASS_PROVIDER
        } else {
            provider
        }
        providerDrafts[provider] = ProviderDraft(
            room = editingConfig.id,
            key = editingConfig.key
        )
    }

    fun onNameChanged(value: String) {
        editingName = value
        validateName(value)
        // Keep the derived VK-TURN proxy tag in step with the location name.
        if (editingConfig.engine == EngineType.VkTurn) {
            updateVkTurnDraft { it }
        }
    }

    fun onServerChanged(value: String) {
        editingConfig = editingConfig.copy(id = value)
        validateServer(value)
    }

    fun onSniChanged(value: String) = Unit

    fun onPasswordChanged(value: String) {
        editingConfig = editingConfig.copy(key = value)
        validateKey(value)
    }

    /**
     * Раскладывает результат установки olcRTC на VPS по локации: первая комната — основная, остальные
     * уезжают в extraRooms и включают мультирум. Ключ и сервис/транспорт берём такие же, как на
     * сервере: разойдись хоть одно поле — комната поднимется, а трафик не пойдёт.
     */
    fun applyOlcRtcServerInstall(provider: String, transport: String, rooms: List<String>, key: String) {
        val clean = rooms.map { it.trim() }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return
        val extras = clean.drop(1).take(LocationConfig.MAX_EXTRA_ROOMS).map {
            ExtraRoom(provider = provider, transport = transport, room = it, key = key)
        }
        editingConfig = editingConfig.copy(
            bypassProvider = provider,
            transport = LocationConfig.normalizeTransport(transport, provider),
            id = clean.first(),
            key = key,
            extraRooms = extras,
            multiRoomEnabled = extras.isNotEmpty(),
        )
        validateServer(clean.first())
        validateKey(key)
    }

    // --- Multi-room (Stealth/Chain aggregation) ---
    fun onMultiRoomToggle(enabled: Boolean) {
        editingConfig = editingConfig.copy(multiRoomEnabled = enabled)
    }

    /** Stage-2 (Chain): bond the rooms into ONE reassembled stream instead of round-robin. */
    fun onMultiRoomBondToggle(enabled: Boolean) {
        editingConfig = editingConfig.copy(multiRoomBond = enabled)
    }

    fun onBondPortChanged(value: String) {
        editingConfig = editingConfig.copy(bondPort = value.filter(Char::isDigit).toIntOrNull() ?: 0)
    }

    fun onExtraRoomAdd() {
        if (editingConfig.extraRooms.size >= LocationConfig.MAX_EXTRA_ROOMS) return
        editingConfig = editingConfig.copy(
            extraRooms = editingConfig.extraRooms +
                ExtraRoom(provider = editingConfig.bypassProvider, transport = editingConfig.transport),
        )
    }

    fun onExtraRoomChanged(index: Int, transform: (ExtraRoom) -> ExtraRoom) {
        val list = editingConfig.extraRooms.toMutableList()
        if (index in list.indices) {
            list[index] = transform(list[index])
            editingConfig = editingConfig.copy(extraRooms = list)
        }
    }

    fun onExtraRoomRemoved(index: Int) {
        editingConfig = editingConfig.copy(
            extraRooms = editingConfig.extraRooms.filterIndexed { i, _ -> i != index },
        )
    }

    fun onCoreChanged(core: ProxyCore) {
        val effective = when {
            // OpenVPN exists only as a sing-box 1.14 endpoint.
            listOfNotNull(editingConfig.proxy, editingConfig.proxy2)
                .any { it.type == ProxyProfile.TYPE_OPENVPN } -> ProxyCore.SingBox
            // xhttp configs can only run on xray-core: coerce a sing-box pick to Xray.
            core == ProxyCore.SingBox && editingConfig.requiresXray() -> ProxyCore.Xray
            else -> core
        }
        editingConfig = editingConfig.copy(core = effective)
    }

    /** Enables/disables the proxy (additional outbound). When off, the location exits directly. */
    fun onProxyEnabledChanged(enabled: Boolean) {
        editingConfig = editingConfig.copy(proxyEnabled = enabled)
    }

    /** Enables/disables Cloudflare WARP chaining for VLESS connections. */
    fun onWarpEnabledChanged(enabled: Boolean) {
        editingConfig = editingConfig.copy(warpEnabled = enabled)
    }

    /** Changes whether WARP runs on client side (WARP -> VLESS) or server side (VLESS -> WARP). */
    fun onWarpModeChanged(mode: WarpMode) {
        editingConfig = editingConfig.copy(warpMode = mode)
    }

    /** Picks the WARP tunnel protocol (WireGuard or AmneziaWG); independent of the client/server side. */
    fun onWarpProtocolChanged(protocol: WarpProtocol) {
        editingConfig = editingConfig.copy(warpProtocol = protocol)
    }

    var warpResetSuccess by mutableStateOf(false)
        private set

    /** Resets the cached WARP config so a fresh clean profile is generated on next connect. */
    fun onResetWarpConfig() {
        viewModelScope.launch {
            locationsRepository.resetTelegramWarpConfig()
            warpResetSuccess = true
        }
    }

    /** Sets this location's routing profile id ("" = global default, NONE_ID = no profile). */
    fun onRoutingProfileChanged(id: String) {
        editingConfig = editingConfig.copy(routingProfileId = id)
    }

    /** Applies an edit to the per-location advanced core options (mux / tfo / sniff / fragment). */
    fun updateAdvanced(transform: (AdvancedCoreConfig) -> AdvancedCoreConfig) {
        val current = editingConfig.advanced ?: AdvancedCoreConfig()
        editingConfig = editingConfig.copy(advanced = transform(current))
    }

    /** Per-client VK Calls join link for a VK-TURN location (not carried in the share link). */
    fun onVkLinkChanged(value: String) {
        updateVkTurnDraft { it.copy(vkLink = value) }
    }

    /**
     * Applies an edit to the VK-TURN draft and rebuilds the derived freeturn:// URI + WireGuard
     * outbound so [editingConfig] stays in sync for saving and validation.
     */
    fun updateVkTurnDraft(transform: (VkTurnDraft) -> VkTurnDraft) {
        val updated = transform(editingVkTurn)
        editingVkTurn = updated
        val (vkturn, proxy) = VkTurnComposer.compose(updated, editingName.ifBlank { "VK-TURN" })
        editingConfig = editingConfig.copy(vkturn = vkturn, proxy = proxy)
    }

    /** Applies an edit to the OpenFlux config and keeps [editingConfig] in sync. */
    fun updateOpenFlux(transform: (OpenFluxConfig) -> OpenFluxConfig) {
        val updated = transform(editingOpenFlux)
        editingOpenFlux = updated
        editingConfig = editingConfig.copy(openFlux = updated)
    }

    /** Applies an edit to the snolc config and keeps [editingConfig] in sync. */
    fun updateSnolc(transform: (SnolcConfig) -> SnolcConfig) {
        val updated = transform(editingSnolc)
        editingSnolc = updated
        editingConfig = editingConfig.copy(snolc = updated)
    }

    /** Applies an edit to the Zapret DPI-bypass config and keeps [editingConfig] in sync. */
    fun updateZapret(transform: (ZapretConfig) -> ZapretConfig) {
        val updated = transform(editingZapret)
        editingZapret = updated
        editingConfig = editingConfig.copy(zapret = updated)
    }

    /** Probes ALT1..ALT7 live and highlights working presets (optionally selecting the winner). */
    fun runZapretAutoTune(applyWinner: Boolean = false) {
        if (zapretAutoTuning) return
        zapretAutoTuning = true
        zapretLastAutoPicked = null
        val snapshot = editingZapret
        viewModelScope.launch {
            try {
                val res = probeZapretAltStrategies(snapshot, forceRefresh = true)
                zapretProbeResults = res.probes
                val winnerInfo = ZapretConfig.ALT_PRESETS.firstOrNull { it.key == res.selectedStrategy }
                val winnerPassed = res.probes.firstOrNull { it.strategyKey == res.selectedStrategy }?.succeeded == true
                zapretLastAutoPicked = when {
                    winnerPassed && winnerInfo != null -> {
                        val rtt = res.probes.firstOrNull { it.strategyKey == res.selectedStrategy }?.rttMs
                        "Рабочий профиль: ${winnerInfo.shortLabel}" + (rtt?.let { " ($it мс)" } ?: "")
                    }
                    res.adminRequired -> {
                        "Для проверки с Root-режимом (WinDivert) нужны права администратора"
                    }
                    else -> {
                        "Ни один ALT не получил TLS ServerHello (проверьте сеть или включённый VPN)"
                    }
                }
                if (applyWinner && winnerPassed) {
                    updateZapret { it.withPreset(res.selectedStrategy) }
                }
            } finally {
                zapretAutoTuning = false
            }
        }
    }

    val zapretLocation: LocationItem?
        get() = locations.firstOrNull { it.config?.engine == EngineType.Zapret }

    val hasZapretLocation: Boolean
        get() = zapretLocation != null

    fun canSelectZapretForCurrentEdit(): Boolean =
        zapretLocation.let { it == null || it.storageId == editingId }

    fun createOrSelectZapretLocation(
        onCreated: () -> Unit = {},
        onAlreadyExists: (String) -> Unit = {},
    ) {
        viewModelScope.launch {
            val existing = zapretLocation
            if (existing != null) {
                locationsRepository.setActiveLocationId(existing.storageId)
                loadLocations()
                onAlreadyExists("Можно создать только 1 локацию Zapret")
                return@launch
            }
            val cfg = LocationConfig(
                name = ZapretConfig.DEFAULT_LOCATION_NAME,
                engine = EngineType.Zapret,
                zapret = ZapretConfig(),
            ).normalized()
            val id = "zapret_dpi"
            locationsRepository.saveLocation(id, cfg)
            locationsRepository.setActiveLocationId(id)
            loadLocations()
            onCreated()
        }
    }

    /** Applies an edit to the MasterDNS (DNS tunnel) config and keeps [editingConfig] in sync. */
    fun updateMasterDns(transform: (MasterDnsConfig) -> MasterDnsConfig) {
        val updated = transform(editingMasterDns)
        editingMasterDns = updated
        editingConfig = editingConfig.copy(masterDns = updated)
    }

    fun onEngineChanged(engine: EngineType) {
        isVlessEngine = false
        isSstpEngine = false
        isNaiveEngine = false
        isHysteria2Engine = false
        if (isWireguardEngine) {
            // Leaving AmneziaWG/WG: hand back the proxy it replaced (nothing for a location that was always WG).
            editingConfig = editingConfig.copy(proxy = wgStashedProxy)
            editingProxyLink = wgStashedLink
            wgStashedProxy = null
            wgStashedLink = ""
            proxyError = null
        }
        val previous = editingConfig.engine
        editingConfig = editingConfig.copy(engine = engine)
        // Clear olcRTC field errors when they are no longer required.
        if (engine == EngineType.Standard) {
            serverError = null
            keyError = null
        }
        if (engine == EngineType.VkTurn) {
            // Materialize the freeturn URI + WireGuard outbound from the current draft so a freshly
            // picked VK-TURN location is immediately consistent.
            updateVkTurnDraft { it }
        } else if (previous == EngineType.VkTurn) {
            // Drop the derived WireGuard outbound so it does not leak into proxy-based engines.
            editingConfig = editingConfig.copy(vkturn = null, proxy = null, proxy2 = null)
            editingProxyLink = ""
            editingProxy2Link = ""
            proxyError = null
            proxy2Error = null
        }
        if (engine == EngineType.MasterDns) {
            // Materialize the MasterDNS config from the current draft so the picked engine is consistent.
            editingConfig = editingConfig.copy(masterDns = editingMasterDns)
        } else if (previous == EngineType.MasterDns) {
            editingConfig = editingConfig.copy(masterDns = null)
        }
        if (engine == EngineType.OpenFlux) {
            editingConfig = editingConfig.copy(openFlux = editingOpenFlux)
        } else if (previous == EngineType.OpenFlux) {
            editingConfig = editingConfig.copy(openFlux = null)
        }
        if (engine == EngineType.Snolc) {
            editingConfig = editingConfig.copy(snolc = editingSnolc)
        } else if (previous == EngineType.Snolc) {
            editingConfig = editingConfig.copy(snolc = null)
        }
        if (engine == EngineType.Zapret) {
            editingConfig = editingConfig.copy(zapret = editingZapret)
            if (editingName.isBlank()) editingName = ZapretConfig.DEFAULT_LOCATION_NAME
        } else if (previous == EngineType.Zapret) {
            editingConfig = editingConfig.copy(zapret = null)
        }
    }

    /** Manual VLESS form: applies [edit] to the main proxy (a fresh VLESS profile when there is none). */
    fun editVless(edit: (ProxyProfile) -> ProxyProfile) {
        val profile = edit(editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_VLESS } ?: ProxyProfile())
        editingConfig = editingConfig.copy(proxy = profile)
        editingProxyLink = ShareLinkComposer.compose(profile).orEmpty() // display-only, like the pasted link
        proxyError = null
    }

    /** Manual SSTP form: applies [edit] to the main proxy (a fresh SSTP profile when there is none). */
    fun editSstp(edit: (ProxyProfile) -> ProxyProfile) {
        val current = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_SSTP }
            ?: ProxyProfile(type = ProxyProfile.TYPE_SSTP, serverPort = 443)
        val profile = edit(current).copy(type = ProxyProfile.TYPE_SSTP)
        editingConfig = editingConfig.copy(proxy = profile)
        editingProxyLink = ShareLinkComposer.compose(profile).orEmpty()
        proxyError = null
    }

    /** Manual Naïve form: applies [edit] to the main proxy (a fresh Naïve profile when there is none). */
    fun editNaive(edit: (ProxyProfile) -> ProxyProfile) {
        val current = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_NAIVE }
            ?: ProxyProfile(type = ProxyProfile.TYPE_NAIVE, serverPort = 443)
        val profile = edit(current).copy(type = ProxyProfile.TYPE_NAIVE)
        editingConfig = editingConfig.copy(proxy = profile)
        editingProxyLink = ShareLinkComposer.compose(profile).orEmpty()
        proxyError = null
    }

    /** Manual Hysteria 2 form: applies [edit] to the main proxy (a fresh Hysteria 2 profile when there is none). */
    fun editHysteria2(edit: (ProxyProfile) -> ProxyProfile) {
        val current = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_HYSTERIA2 }
            ?: ProxyProfile(type = ProxyProfile.TYPE_HYSTERIA2, serverPort = 443, security = ProxyProfile.SECURITY_TLS)
        val profile = edit(current).copy(type = ProxyProfile.TYPE_HYSTERIA2, security = ProxyProfile.SECURITY_TLS)
        editingConfig = editingConfig.copy(proxy = profile)
        editingProxyLink = ShareLinkComposer.compose(profile).orEmpty()
        proxyError = null
    }

    /** Parses a pasted proxy share link or raw sing-box outbound into [editingConfig].proxy. */
    fun onProxyLinkChanged(value: String) {
        editingProxyLink = value
        val trimmed = value.trim()
        if (trimmed.isBlank()) {
            editingConfig = editingConfig.copy(proxy = null)
            proxyError = null
            return
        }
        val profile = ShareLinkParser.parse(trimmed) ?: rawOutboundProfile(trimmed) ?: sstpHostFallback(trimmed)
        if (profile != null && profile.isComplete()) {
            editingConfig = editingConfig.copy(proxy = profile)
            if (profile.type == ProxyProfile.TYPE_VLESS) isVlessEngine = true
            if (profile.type == ProxyProfile.TYPE_SSTP) isSstpEngine = true
            if (profile.type == ProxyProfile.TYPE_NAIVE) isNaiveEngine = true
            if (profile.type == ProxyProfile.TYPE_HYSTERIA2) isHysteria2Engine = true
            proxyError = null
        } else {
            editingConfig = editingConfig.copy(proxy = null)
            proxyError = "Unrecognized proxy link or sing-box config"
        }
    }

    /** In SSTP mode, allow pasting `https://xxxxx.netcraze.link/` or bare `host[:port]` into the link box. */
    private fun sstpHostFallback(trimmed: String): ProxyProfile? {
        if (!isSstpEngine && editingConfig.proxy?.type != ProxyProfile.TYPE_SSTP) return null
        if (trimmed.contains("://") && !trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) {
            return null
        }
        val host = org.olcbox.app.vpn.SstpConfigJson.sanitizeServerHost(trimmed)
        if (host.isBlank() || host.contains(' ')) return null
        val cur = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_SSTP }
        return (cur ?: ProxyProfile(type = ProxyProfile.TYPE_SSTP, serverPort = 443)).copy(
            type = ProxyProfile.TYPE_SSTP,
            server = host,
            serverPort = cur?.serverPort?.takeIf { it in 1..65535 } ?: 443,
        )
    }

    /**
     * The «AmneziaWG/WG» engine is a Standard location whose main proxy is a wg-quick INI that the awgproxy engine
     * runs — with obfuscation parameters it is AmneziaWG, without them plain WireGuard. Same connect path as before.
     */
    val isWireguardEngine: Boolean
        get() = editingConfig.engine == EngineType.Standard && editingConfig.proxy?.type == ProxyProfile.TYPE_AMNEZIAWG

    /** True when the INI has every parameter the engine refuses to start without (an empty template does not). */
    private val wireguardConfigUsable: Boolean
        get() = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_AMNEZIAWG }
            ?.let { AwgIniEditor.missing(it.awgConfig).isEmpty() } ?: true

    /** What the INI still lacks, for the editor's hint. */
    val wireguardMissing: List<String>
        get() = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_AMNEZIAWG }
            ?.let { AwgIniEditor.missing(it.awgConfig) }.orEmpty()

    // What the engine pushed aside when it was picked, and the obfuscation removed by switching to plain WireGuard.
    private var wgStashedProxy: ProxyProfile? = null
    private var wgStashedLink: String = ""
    private var awgBackup: List<Pair<String, String>> = emptyList()

    /** The «VLESS» entry of the type picker: a Standard location whose main proxy is a hand-made VLESS. */
    var isVlessEngine by mutableStateOf(false)
        private set

    fun onVlessEngineSelected() {
        if (isVlessEngine) return
        onEngineChanged(EngineType.Standard)
        if (editingConfig.proxy?.type != ProxyProfile.TYPE_VLESS) {
            editingConfig = editingConfig.copy(proxy = null)
            editingProxyLink = ""
            proxyError = null
        }
        isVlessEngine = true
        isSstpEngine = false
        isNaiveEngine = false
        isHysteria2Engine = false
    }

    /** The «SSTP» entry of the type picker: a Standard location whose main proxy is a hand-made SSTP. */
    var isSstpEngine by mutableStateOf(false)
        private set

    fun onSstpEngineSelected() {
        if (isSstpEngine) return
        onEngineChanged(EngineType.Standard)
        if (editingConfig.proxy?.type != ProxyProfile.TYPE_SSTP) {
            val sstpProfile = ProxyProfile(type = ProxyProfile.TYPE_SSTP, serverPort = 443)
            editingConfig = editingConfig.copy(proxy = sstpProfile)
            editingProxyLink = ShareLinkComposer.compose(sstpProfile).orEmpty()
            proxyError = null
        }
        isSstpEngine = true
        isVlessEngine = false
        isNaiveEngine = false
        isHysteria2Engine = false
    }

    /** The «Naïve» entry of the type picker: a Standard location whose main proxy is a hand-made Naïve. */
    var isNaiveEngine by mutableStateOf(false)
        private set

    fun onNaiveEngineSelected() {
        if (isNaiveEngine) return
        onEngineChanged(EngineType.Standard)
        if (editingConfig.proxy?.type != ProxyProfile.TYPE_NAIVE) {
            val naiveProfile = ProxyProfile(type = ProxyProfile.TYPE_NAIVE, serverPort = 443)
            editingConfig = editingConfig.copy(proxy = naiveProfile)
            editingProxyLink = ShareLinkComposer.compose(naiveProfile).orEmpty()
            proxyError = null
        }
        isNaiveEngine = true
        isVlessEngine = false
        isSstpEngine = false
        isHysteria2Engine = false
    }

    /** The «Hysteria 2» entry of the type picker: a Standard location whose main proxy is a hand-made Hysteria 2. */
    var isHysteria2Engine by mutableStateOf(false)
        private set

    fun onHysteria2EngineSelected() {
        if (isHysteria2Engine) return
        onEngineChanged(EngineType.Standard)
        if (editingConfig.proxy?.type != ProxyProfile.TYPE_HYSTERIA2) {
            val hy2Profile = ProxyProfile(type = ProxyProfile.TYPE_HYSTERIA2, serverPort = 443, security = ProxyProfile.SECURITY_TLS)
            editingConfig = editingConfig.copy(proxy = hy2Profile)
            editingProxyLink = ShareLinkComposer.compose(hy2Profile).orEmpty()
            proxyError = null
        }
        isHysteria2Engine = true
        isVlessEngine = false
        isSstpEngine = false
        isNaiveEngine = false
    }

    /** Picks the AmneziaWG/WG engine: an empty AmneziaWG template to fill in or paste over. */
    fun onWireguardEngineSelected() {
        if (isWireguardEngine) return
        onEngineChanged(EngineType.Standard)
        wgStashedProxy = editingConfig.proxy
        wgStashedLink = editingProxyLink
        editingProxyLink = ""
        proxyError = null
        applyWireguardIni(AwgIniEditor.skeleton(awg = true))
    }

    /** AmneziaWG (obfuscation parameters) or plain WireGuard (none); the removed parameters come back on the way back. */
    fun onWireguardProtocolChanged(awg: Boolean) {
        val proxy = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_AMNEZIAWG } ?: return
        val ini = proxy.awgConfig
        if (awg == AwgIniEditor.isAwg(ini)) return
        if (awg) {
            val restored = awgBackup.fold(ini) { acc, (key, value) -> AwgIniEditor.set(acc, key, value) }
            applyWireguardIni(AwgIniEditor.toAmneziaWg(restored))
        } else {
            awgBackup = AwgIniEditor.obfuscation(ini)
            applyWireguardIni(AwgIniEditor.toWireGuard(ini))
        }
    }

    /** The whole INI typed or pasted into the text field. */
    fun onWireguardIniChanged(text: String) {
        applyWireguardIni(text.replace("\r\n", "\n").replace('\r', '\n'))
    }

    /** Stores [ini] as the main proxy, keeping its tag; server/port follow the Endpoint for the list and de-duplication. */
    private fun applyWireguardIni(ini: String) {
        val previous = editingConfig.proxy?.takeIf { it.type == ProxyProfile.TYPE_AMNEZIAWG }
        val (host, port) = AwgIniEditor.endpoint(ini)
        val profile = (previous ?: ProxyProfile(tag = "AmneziaWG", type = ProxyProfile.TYPE_AMNEZIAWG)).copy(
            server = host.ifBlank { "amneziawg" },
            serverPort = port,
            awgConfig = ini,
        )
        editingConfig = editingConfig.copy(proxy = profile)
    }

    /**
     * Fine-tuning editor (Settings → «Разрешить редактирование конфигураций»): sets one parameter in the
     * AmneziaWG INI of the main proxy; a blank value removes it. Everything else in the INI stays as it was.
     */
    fun onAwgKnobChanged(knob: AwgIniEditor.Knob, value: String) {
        val proxy = editingConfig.proxy ?: return
        if (proxy.type != ProxyProfile.TYPE_AMNEZIAWG) return
        applyWireguardIni(AwgIniEditor.set(proxy.awgConfig, knob.key, AwgIniEditor.filter(value, knob.kind), knob.section))
    }

    /** Parses a pasted link for the optional SECOND (cascade) proxy into [editingConfig].proxy2. */
    fun onProxy2LinkChanged(value: String) {
        editingProxy2Link = value
        val trimmed = value.trim()
        if (trimmed.isBlank()) {
            editingConfig = editingConfig.copy(proxy2 = null)
            proxy2Error = null
            return
        }
        val profile = proxyFromAnyLink(trimmed)
        if (profile != null && profile.isComplete()) {
            // For Standard/Chain the MAIN proxy editor is hidden (it normally comes from an import), so
            // this "additional proxy" is the ONLY visible proxy field. If there's no valid main proxy
            // yet, the user clearly means THIS to be their proxy → assign it as the main (otherwise the
            // location can't save: Chain/Standard isFormValid requires a complete main proxy). When a
            // main proxy already exists, it's a genuine SECOND/cascade hop (proxy2).
            val isChainOrStd = editingConfig.engine == EngineType.Standard || editingConfig.engine == EngineType.Chain
            if (isChainOrStd && editingConfig.proxy?.isComplete() != true) {
                editingConfig = editingConfig.copy(proxy = profile)
                editingProxyLink = trimmed
                proxy2Error = null
            } else {
                // Foolproofing: refuse the user's OWN main proxy as the cascade exit — chaining a node
                // through itself loops / can't work (and is the usual mistake of pasting the same link).
                val main = editingConfig.proxy
                if (main != null && main.isComplete() && main.isSameNodeAs(profile)) {
                    editingConfig = editingConfig.copy(proxy2 = null)
                    proxy2Error = org.olcbox.app.ui.i18n.stringsFor(
                        org.olcbox.app.ui.i18n.LocalizationState.effective
                    ).secondProxySameAsMain
                    return
                }
                editingConfig = editingConfig.copy(proxy2 = profile)
                proxy2Error = null
            }
        } else {
            editingConfig = editingConfig.copy(proxy2 = null)
            proxy2Error = "Unrecognized proxy link or sing-box config"
        }
    }

    /**
     * Resolves a pasted cascade-proxy link to a [ProxyProfile]: a normal share link / sing-box JSON,
     * OR a `yptun://inbound` link (carrying a whole [LocationConfig]) — in which case its primary proxy
     * (or second proxy) is used as the cascade hop.
     */
    private fun proxyFromAnyLink(trimmed: String): ProxyProfile? {
        ShareLinkParser.parse(trimmed)?.let { return it }
        rawOutboundProfile(trimmed)?.let { return it }
        // When the pasted yptun://inbound is itself a 2-hop cascade, chain through its EXIT (proxy2)
        // so my hop's public IP matches the shared location's exit; fall back to its main proxy.
        YptunInboundCodec.parse(trimmed)?.let { config -> return config.proxy2 ?: config.proxy }
        return null
    }

    private fun rawOutboundProfile(text: String): ProxyProfile? {
        if (!text.startsWith("{")) return null
        val obj = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val server = obj["server"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val port = obj["server_port"]?.jsonPrimitive?.intOrNull ?: 0
        val tag = obj["tag"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: server
        return ProxyProfile(
            tag = tag,
            type = type,
            server = server,
            serverPort = port,
            rawOutbound = text
        )
    }

    fun onBypassProviderChanged(value: String) {
        val provider = LocationConfig.normalizeProvider(value)
        val currentProvider = LocationConfig.normalizeProvider(editingConfig.bypassProvider)
        if (provider == currentProvider) return

        providerDrafts[currentProvider] = ProviderDraft(
            room = editingConfig.id,
            key = editingConfig.key
        )

        if (provider != LocationConfig.PROVIDER_JITSI) {
            editingServiceProvider = provider
        }

        val restored = providerDrafts[provider] ?: ProviderDraft()

        editingConfig = editingConfig.copy(
            bypassProvider = provider,
            transport = LocationConfig.normalizeTransport(editingConfig.transport, provider),
            id = restored.room,
            key = restored.key
        )
        serverError = null
        keyError = null
    }

    fun onTransportChanged(value: String) {
        editingConfig = editingConfig.copy(
            transport = LocationConfig.normalizeTransport(value, editingConfig.bypassProvider)
        )
    }

    fun onVp8FpsChanged(value: String) {
        editingConfig = editingConfig.copy(
            vp8Fps = value.filter { it.isDigit() }.toIntOrNull() ?: 0
        )
    }

    fun onVp8BatchChanged(value: String) {
        editingConfig = editingConfig.copy(
            vp8Batch = value.filter { it.isDigit() }.toIntOrNull() ?: 0
        )
    }

    fun onSubscriptionIntervalChanged(value: String) {
        editingSubscriptionIntervalHours = value.filter { it.isDigit() }.take(3)
    }

    private fun validateName(name: String) {
        nameError = when {
            name.isBlank() -> "Name cannot be empty"
            name.length > 45 -> "Name is too long (max 45 chars)"
            else -> null
        }
    }

    private fun validateServer(server: String) {
        val roomLabel = if (editingConfig.bypassProvider == LocationConfig.PROVIDER_JITSI) {
            "Room URL"
        } else {
            "Room ID"
        }
        serverError = when {
            server.isBlank() -> "$roomLabel cannot be empty"
            server.length > 256 -> "$roomLabel is too long"
            else -> null
        }
    }

    private fun validateKey(key: String) {
        keyError = when {
            key.isBlank() -> "Key cannot be empty"
            !key.matches(Regex("^[a-fA-F0-9]{64}$")) -> "Key must be 64 hex characters"
            else -> null
        }
    }

    fun saveEditing(onComplete: () -> Unit) {
        validateName(editingName)
        if (editingConfig.engine == EngineType.Stealth || editingConfig.engine == EngineType.Chain) {
            validateServer(editingConfig.id)
            validateKey(editingConfig.key)
        } else {
            serverError = null
            keyError = null
        }

        if (!isFormValid || isSaving) return

        viewModelScope.launch {
            isSaving = true

            val finalConfig = editingConfig.copy(name = editingName).normalized()

            if (finalConfig.engine == EngineType.Zapret) {
                val otherZapret = locations.firstOrNull {
                    it.config?.engine == EngineType.Zapret && it.storageId != editingId
                }
                if (otherZapret != null) {
                    locationsRepository.setActiveLocationId(otherZapret.storageId)
                    loadLocations()
                    delay(300)
                    onComplete()
                    isSaving = false
                    return@launch
                }
            }

            // Dedup on add: if this is a brand-new location identical to one already saved, just select
            // the existing one instead of creating a duplicate.
            if (editingId == null) {
                val key = finalConfig.dedupKey()
                val existing = locations.firstOrNull { it.config?.dedupKey() == key }
                if (existing != null) {
                    locationsRepository.setActiveLocationId(existing.storageId)
                    loadLocations()
                    delay(600)
                    onComplete()
                    isSaving = false
                    return@launch
                }
            }

            val id = editingId ?: "custom_${(100..999).random()}"

            locationsRepository.saveLocation(id, finalConfig)
            editingSubscriptionUrl?.let { url ->
                val interval = editingSubscriptionIntervalHours.toIntOrNull()
                    ?: SubscriptionMetadata.DEFAULT_UPDATE_INTERVAL_HOURS
                locationsRepository.setSubscriptionUpdateInterval(url, interval)
            }
            locationsRepository.setActiveLocationId(id)

            loadLocations()

            delay(600)

            onComplete()

            isSaving = false
        }
    }

    fun deleteLocation(id: String, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            locationsRepository.deleteLocation(id)
            loadLocations(onComplete)
        }
    }

    /** Turns automatic refresh on/off for a single subscription (by URL), then reloads the list. */
    fun setSubscriptionAutoUpdate(subscriptionUrl: String, enabled: Boolean) {
        viewModelScope.launch {
            locationsRepository.setSubscriptionAutoUpdate(subscriptionUrl, enabled)
            loadLocations()
        }
    }

    /** Gives a subscription (by URL) the user's own name — blank restores the panel's — then reloads. */
    fun renameSubscription(subscriptionUrl: String, name: String) {
        viewModelScope.launch {
            locationsRepository.setSubscriptionCustomName(subscriptionUrl, name)
            loadLocations()
        }
    }

    /** Own VK call link(s) of a (locked) VK-TURN location; blank = the subscription's again. */
    fun setLocationVkLink(storageId: String, link: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            locationsRepository.setLocationVkLink(storageId, link)
            loadLocations()
            onDone()
        }
    }

    /** Client-side VK-TURN settings for a locked location; survives subscription refreshes. */
    fun setLocationVkSettings(
        storageId: String,
        link: String,
        override: org.olcbox.app.data.model.LockedVkSettingsOverride,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            locationsRepository.setLocationVkSettings(storageId, link, override)
            loadLocations()
            onDone()
        }
    }

    /** Pins / unpins a location, then reloads the list. */
    fun setLocationPinned(storageId: String, pinned: Boolean) {
        viewModelScope.launch {
            locationsRepository.setLocationPinned(storageId, pinned)
            loadLocations()
        }
    }

    /** Updates in-memory location order immediately during a drag gesture. */
    fun previewReorderLocations(orderedIds: List<String>) {
        if (orderedIds.size < 2) return
        val byId = locations.associateBy { it.storageId }
        val reorderedSubset = orderedIds.mapNotNull { byId[it] }
        if (reorderedSubset.size != orderedIds.distinct().size) return
        val subsetSet = orderedIds.toSet()
        val iter = reorderedSubset.iterator()
        val updated = locations.map { item ->
            if (item.storageId in subsetSet && iter.hasNext()) iter.next() else item
        }
        if (updated.map { it.storageId } != locations.map { it.storageId }) {
            locations.clear()
            locations.addAll(updated)
        }
    }

    /** Persists the reordered subset to storage after a drag gesture ends. */
    fun commitReorderLocations(orderedIds: List<String>) {
        if (orderedIds.size < 2) return
        previewReorderLocations(orderedIds)
        viewModelScope.launch {
            locationsRepository.reorderLocations(orderedIds)
            loadLocations()
        }
    }

    /** Re-points a subscription (by URL) at [newUrl], then reloads the list. [onResult] gets false when refused. */
    fun changeSubscriptionUrl(oldUrl: String, newUrl: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val changed = locationsRepository.changeSubscriptionUrl(oldUrl, newUrl)
            if (changed) loadLocations()
            onResult(changed)
        }
    }

    /** Writes [link] as the cascade of EVERY server of a subscription (blank removes it), then reloads. [onResult] gets false when refused. */
    fun setSubscriptionCascade(subscriptionUrl: String, link: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = locationsRepository.setSubscriptionCascade(subscriptionUrl, link)
            if (ok) loadLocations()
            onResult(ok)
        }
    }

    /** Deletes several locations at once (e.g. all configs of one subscription) in a single rewrite. */
    fun deleteLocations(ids: List<String>, onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            locationsRepository.deleteLocations(ids)
            loadLocations(onComplete)
        }
    }

    /** Deletes every location that belongs to any subscription, keeping custom ones. */
    fun deleteAllSubscriptions(onComplete: () -> Unit = {}) {
        val ids = locations.filter { !it.subscriptionUrl.isNullOrBlank() }.map { it.storageId }
        deleteLocations(ids, onComplete)
    }

    /** Deletes all locations (subscriptions and custom). */
    fun deleteAllLocations(onComplete: () -> Unit = {}) {
        val ids = locations.map { it.storageId }
        deleteLocations(ids, onComplete)
    }

    /**
     * Storage ids of CUSTOM (non-subscription) locations that were probed and found unreachable
     * (a present-but-null entry in the latest ping results). Subscription locations are never included.
     */
    private fun unreachableCustomLocationIds(): List<String> {
        val pings = currentPingsSnapshot()
        return locations
            .filter { it.subscriptionUrl.isNullOrBlank() }
            // VK-TURN / MasterDNS / OpenFlux can't be pinged off-tunnel (their result is null until
            // connected) — NEVER treat them as unreachable / delete them.
            .filter {
                it.config?.engine != EngineType.VkTurn && it.config?.engine != EngineType.MasterDns &&
                    it.config?.engine != EngineType.OpenFlux && it.config?.engine != EngineType.Snolc &&
                        it.config?.engine != EngineType.Zapret
            }
            .map { it.storageId }
            .filter { pings.containsKey(it) && pings[it] == null }
    }

    /**
     * Deletes custom locations that the last ping pass marked unreachable. Subscriptions are left
     * untouched. [onComplete] receives how many were removed (0 = nothing matched).
     */
    fun deleteUnreachableCustomLocations(onComplete: (Int) -> Unit = {}) {
        val ids = unreachableCustomLocationIds()
        if (ids.isEmpty()) {
            onComplete(0)
            return
        }
        deleteLocations(ids) { onComplete(ids.size) }
    }

    /**
     * Storage ids of CUSTOM locations whose configuration duplicates another location's. Subscription
     * entries seed the "seen" set first (so a custom copy of a subscription server counts as the
     * duplicate), and within the custom list the first occurrence is kept. Subscriptions are never
     * returned for deletion.
     */
    private fun duplicateCustomLocationIds(): List<String> {
        val seen = mutableSetOf<LocationConfig>()
        // Seed with subscription configs first so a custom duplicate of a subscription server is removed.
        locations
            .filter { !it.subscriptionUrl.isNullOrBlank() }
            .forEach { it.config?.dedupKey()?.let(seen::add) }
        val duplicates = mutableListOf<String>()
        locations
            .filter { it.subscriptionUrl.isNullOrBlank() }
            .forEach { item ->
                val key = item.config?.dedupKey() ?: return@forEach
                if (!seen.add(key)) duplicates.add(item.storageId)
            }
        return duplicates
    }

    /**
     * Deletes duplicate custom locations (identical configuration), keeping one copy of each.
     * Subscriptions are left untouched. [onComplete] receives how many were removed.
     */
    fun deleteDuplicateLocations(onComplete: (Int) -> Unit = {}) {
        val ids = duplicateCustomLocationIds()
        if (ids.isEmpty()) {
            onComplete(0)
            return
        }
        deleteLocations(ids) { onComplete(ids.size) }
    }

    private companion object {
        // Retry a few times: the proxy-HEAD probe spins a throwaway xray that binds a random local
        // port, so under a big batch (300+ "own" locations pinged at once) a transient port collision
        // or resource hiccup would otherwise show a false "unavailable". Each attempt re-rolls the port.
        const val LOCATION_PING_ATTEMPTS = 3
        const val LOCATION_PING_TIMEOUT_MS = 12_000L
        const val LOCATION_PING_RETRY_DELAY_MS = 150L
        const val LOCATION_PING_PARALLELISM = 5
        const val PING_EMIT_THROTTLE_MS = 150L
        /** Completed pings needed before the pass shows an estimated time to the end. */
        const val PING_ETA_MIN_SAMPLES = 5
    }

    private data class ProviderDraft(
        val room: String = "",
        val key: String = ""
    )
}
