import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import dev.nucleusframework.composenativetray.tray.api.Tray as NativeTray
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.awt.awtEventOrNull
import org.olcbox.app.desktop.DesktopElevation
import org.olcbox.app.desktop.DesktopSingleInstance
import org.olcbox.app.desktop.GlobalHotkey
import org.olcbox.app.desktop.HotkeyBinding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.security.SecureRandom
import kotlin.math.min
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix
import org.olcbox.app.CurrentAppInfo
import org.olcbox.app.data.datasource.JvmLocationsDataSourceImpl
import org.olcbox.app.data.datasource.LocationsRepositoryImpl
import org.olcbox.app.data.exporter.JvmLogExporter
import org.olcbox.app.vpn.desktop.DesktopExtensionBridge
import org.olcbox.app.vpn.desktop.isTilingCompositor
import org.olcbox.app.data.identity.PersistentDeviceIdentityProvider
import org.olcbox.app.data.importer.JvmConfigImporter
import org.olcbox.app.data.share.ConfigShareService
import org.olcbox.app.data.share.SubscriptionShareItem
import org.olcbox.app.ui.OlcboxAppContent
import org.olcbox.app.ui.activities.AppSettingsSheet
import org.olcbox.app.vpn.AndroidSocksProxySettings
import org.olcbox.app.vpn.AndroidSplitTunnelSettings
import org.olcbox.app.ui.components.ApplicationSocksProxySettings
import org.olcbox.app.ui.components.ApplicationSettingsSheet
import org.olcbox.app.ui.components.ApplicationUpdateOfferSheet
import org.olcbox.app.ui.features.home.HomeScreenViewModel
import org.olcbox.app.ui.features.locations.LocationItem
import org.olcbox.app.ui.features.locations.LocationViewModel
import org.olcbox.app.ui.navigation.AppScreen
import org.olcbox.app.ui.theme.AppTheme
import org.olcbox.app.update.AppUpdateInfo
import org.olcbox.app.update.AppUpdateSettings
import org.olcbox.app.update.AppUpdateService
import org.olcbox.app.update.installedDesktopFingerprint
import org.olcbox.app.update.DesktopUpdateOutcome
import org.olcbox.app.update.JvmUpdateInstaller
import org.olcbox.app.update.UpdateStageKind
import org.olcbox.app.update.JvmUpdateSettingsStore
import org.olcbox.app.update.identity
import org.olcbox.app.update.isDownloaded
import org.olcbox.app.update.isUpdateCheckDue
import org.olcbox.app.update.shouldShowOffer
import org.olcbox.app.vpn.DesktopSocksProxySettings
import org.olcbox.app.vpn.DesktopVpnManager
import org.olcbox.app.vpn.JvmDesktopSocksProxySettingsStore

private class DesktopAppDependencies {
    private val locationsDataSource = JvmLocationsDataSourceImpl()
    val configImporter = JvmConfigImporter()

    val locationsRepository = LocationsRepositoryImpl(locationsDataSource)
    val updateService = AppUpdateService(
        deviceIdentityProvider = PersistentDeviceIdentityProvider(locationsDataSource),
        // Picks the delta bundle generated against THIS installed image (see installedDesktopFingerprint).
        installedFingerprint = { installedDesktopFingerprint() },
        // A portable updates by replacing its own .exe, so it must be offered the portable asset.
        preferPortableAsset = org.olcbox.app.desktop.DesktopRuntimeMode.isPortable
    )
    val updateSettingsStore = JvmUpdateSettingsStore()
    val updateInstaller = JvmUpdateInstaller()
    val socksProxySettingsStore = JvmDesktopSocksProxySettingsStore()

    val settings = org.olcbox.app.vpn.desktop.DesktopSettingsController()

    val vpnManager = DesktopVpnManager(locationsRepository).also { manager ->
        manager.connectionModeProvider = { settings.connectionMode.value }
        manager.setSystemProxyProvider = { settings.appBehavior.value.setSystemProxy }
        // Gate the 2s tunnel-counter sampling on the "speed on home" setting, so the default-off
        // toggle costs nothing and flipping it mid-session takes effect on the next tick.
        manager.speedSamplingProvider = { settings.appBehavior.value.showSpeedOnHome }
    }

    /**
     * Telegram-over-WARP proxy: its own AmneziaWG tunnel + local SOCKS5, independent of the main VPN
     * (so it keeps working whether or not the tunnel is up). Logs land in the same in-app journal.
     */
    val telegramProxy = org.olcbox.app.vpn.telegram.DesktopTelegramProxy { line ->
        vpnManager.appendLog(line)
    }

    // jpackage builds the launcher as a GUI binary, so stderr goes nowhere: a crash inside the
    // composition closed the window and left not one line behind — which is why «ошибки на кнопках
    // на винде» stayed unexplained for weeks. Route it into the journal, which is mirrored to
    // %APPDATA%\YPtun\yptun.log, so the next one arrives with a stack trace attached.
    init {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(trace))
                vpnManager.appendLog("CRASH in ${thread.name}: $trace")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    val homeViewModel = HomeScreenViewModel(
        vpnManager = vpnManager,
        locationsRepository = locationsRepository,
        configImporter = configImporter,
        logExporter = JvmLogExporter()
    )

    val locationViewModel = LocationViewModel(locationsRepository)

    /**
     * Loopback control API the Chrome extension drives. A browser extension has no sockets of its
     * own, so this app IS the extension's engine: it pastes a link here and points chrome.proxy at
     * the HTTP port the bridge raises. See [DesktopExtensionBridge].
     */
    val extensionBridge = DesktopExtensionBridge(
        repository = locationsRepository,
        vpnManager = vpnManager,
        log = { line -> vpnManager.appendLog(line) },
    ).also { it.start() }

    fun close() {
        extensionBridge.stop()
        telegramProxy.close()
        vpnManager.close()
    }
}

private const val WINDOWS_ELEVATED_START_ARGUMENT = "--olcbox-start-vpn-after-elevation"

/**
 * Keeps an AWT window's own background on the theme colour.
 *
 * Compose Desktop draws into a plain [java.awt.Window] whose background is white until Skia paints —
 * which is a visible white flash every time a new window appears (the hotkey / My-IP dialogs) and
 * during resizes. Compose never touches it, so it is set here and re-set whenever the theme changes.
 */
@Composable
private fun PaintNativeWindowBackground(window: java.awt.Window, color: Color) {
    LaunchedEffect(window, color) {
        runCatching { window.background = java.awt.Color(color.toArgb(), false) }
    }
}

fun main(args: Array<String>) {
    // Before anything can load Skiko: apply a render API saved by an earlier blank-window recovery.
    org.olcbox.app.desktop.DesktopRender.applySaved()

    // TUN mode needs administrator rights, and a process cannot acquire them while it runs — it has
    // to come back through UAC. Asking here, before the first window exists, is the difference
    // between one UAC prompt at launch and the app visibly closing and reopening the first time the
    // user presses Connect (worst on the portable build, which then only connected on the second
    // try). Proxy mode needs nothing and is never asked. If this returns true the elevated copy is
    // already starting and this one must go away without ever painting a window.
    if (DesktopElevation.relaunchElevatedForStartup(args)) return

    // One YPtun per machine. Launching the .exe again used to bring up a whole second copy — two
    // trays, two engine controllers, both grabbing the same local ports and settings files. A later
    // launch now just raises the window of the copy that is already running and exits.
    // The copy that came back through UAC is the exception: its predecessor is still shutting down,
    // and it must wait for the port rather than mistake itself for a duplicate.
    val relaunchedAfterElevation = DesktopElevation.STARTUP_ELEVATION_ARGUMENT in args ||
        WINDOWS_ELEVATED_START_ARGUMENT in args
    val claimed = if (relaunchedAfterElevation) {
        DesktopSingleInstance.claimAfterPredecessorExits(::requestWindowToFront)
    } else {
        DesktopSingleInstance.claim(args, ::requestWindowToFront)
    }
    if (!claimed) return

    runApp(args)
}

/**
 * Set by the running app so a second launch can raise its window and hand over the link it was
 * opened with (see [DesktopSingleInstance]). Held here rather than inside the composition because it
 * is called from a plain socket thread.
 */
@Volatile
private var showWindowRequest: ((link: String?) -> Unit)? = null

private fun requestWindowToFront(link: String?) {
    val request = showWindowRequest ?: return
    javax.swing.SwingUtilities.invokeLater { runCatching { request(link) } }
}

/**
 * Ends the process, rather than just the Compose application.
 *
 * `exitApplication()` only ends the composition; the JVM lives on until every non-daemon thread has
 * finished, and the tray icon, the AWT event loop and the JDK's own HTTP server threads are all
 * non-daemon. That is why «Выход» left YPtun running in the background — invisible, still holding
 * its ports, and the reason a later launch then looked like a duplicate. Cleanup runs first
 * (dependencies.close() stops the tunnel and puts the system proxy back), and the shutdown hooks
 * registered by the proxy controller still run inside exitProcess.
 */
/**
 * True where the custom tray menu window cannot be relied on: Windows 10 (build < 22000), or a Windows
 * whose build can't be read. Windows 11 keeps the custom menu.
 */
private fun useNativeTrayMenu(): Boolean {
    if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return false
    val build = runCatching {
        com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(
            com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE,
            "SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion",
            "CurrentBuildNumber",
        ).trim().toInt()
    }.getOrNull()
    return build == null || build < 22000
}

private fun quitApplication(dependencies: DesktopAppDependencies) {
    runCatching { dependencies.close() }
    runCatching { DesktopSingleInstance.release() }
    kotlin.system.exitProcess(0)
}

private fun runApp(args: Array<String>) = application {
    // Configure JNA to find native libraries in resources
    System.setProperty(
        "jna.library.path",
        System.getProperty("jna.library.path", "") +
                File.pathSeparator +
                File(System.getProperty("user.dir"), "native").absolutePath
    )

    val dependencies = remember { DesktopAppDependencies() }
    var currentScreen by remember { mutableStateOf<AppScreen>(AppScreen.Home) }
    var showDesktopSettings by remember { mutableStateOf(false) }
    var isWindowVisible by remember { mutableStateOf(true) }
    var trayMenuVisible by remember { mutableStateOf(false) }
    var hotkeyBinding by remember { mutableStateOf(loadHotkeyBinding()) }
    var hotkeyDialogVisible by remember { mutableStateOf(false) }
    // True while the "tunnel mode needs administrator rights" confirmation is on screen.
    var tunElevationPrompt by remember { mutableStateOf(false) }
    // Shown when activating Zapret on Windows without admin rights so WinDivert + system DPI bypass can run.
    var zapretElevationPrompt by remember { mutableStateOf(false) }
    var zapretElevationDeclined by remember { mutableStateOf(false) }
    var showMyIpDialog by remember { mutableStateOf(false) }

    fun handleVpnToggle() {
        val st = dependencies.homeViewModel.state.value
        val activeEngine = st.selectedLocation?.config?.engine
        if (!st.isVpnConnected &&
            !st.isVpnLoading &&
            activeEngine == org.olcbox.app.data.model.EngineType.Zapret &&
            DesktopElevation.needsAdministratorForZapret() &&
            !zapretElevationDeclined
        ) {
            zapretElevationPrompt = true
        } else {
            dependencies.homeViewModel.ToggleVpn()
        }
    }

    // Global hotkey: start the Win32 listener once; it toggles the VPN from anywhere. No default —
    // only active when the user has bound a combination (persisted in java prefs).
    DisposableEffect(Unit) {
        if (GlobalHotkey.isSupported) {
            GlobalHotkey.start(hotkeyBinding) { handleVpnToggle() }
        }
        onDispose { GlobalHotkey.stop() }
    }
    LaunchedEffect(hotkeyBinding) { GlobalHotkey.setBinding(hotkeyBinding) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var updateSettings by remember { mutableStateOf(AppUpdateSettings()) }
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var updateOffer by remember { mutableStateOf<AppUpdateInfo?>(null) }
    // Newer release that is not downloaded yet — drives the Home banner, exactly like Android.
    var updateAvailable by remember { mutableStateOf<AppUpdateInfo?>(null) }
    // The banner lives only in memory, so the first check of every launch must really run.
    var updateCheckedThisLaunch by remember { mutableStateOf(false) }
    var sharePayload by remember { mutableStateOf<Pair<String, String>?>(null) }
    var desktopNotice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // A share link the app was opened with through a registered URL scheme — at startup, or handed
    // over by a second launch (see DesktopSingleInstance).
    fun importLink(link: String) {
        dependencies.homeViewModel.onImportFullConfig(
            link,
            onComplete = {
                dependencies.locationViewModel.loadLocations {
                    dependencies.homeViewModel.loadCurrentConfig()
                }
                desktopNotice = strings().importedFromLink
            },
            onError = { message -> desktopNotice = message }
        )
    }
    val trayHomeState by dependencies.homeViewModel.state.collectAsState()

    suspend fun saveUpdateSettings(settings: AppUpdateSettings) {
        val normalized = settings.normalized()
        updateSettings = normalized
        dependencies.updateSettingsStore.save(normalized)
    }

    fun checkUpdate(manual: Boolean) {
        scope.launch {
            // Desktop applies an update the moment it is fetched (delta swap / installer), so "downloaded"
            // never means "installed": a download that opened nothing (old portable bug, cancelled UAC,
            // closed installer) left the flag set and every later check said "latest already downloaded"
            // while the app was still behind. Only the version comparison decides here; the stale flag is
            // dropped (and persisted away below).
            val previousSettings = updateSettings.copy(lastDownloadedUpdateVersion = null)
            val checkStartedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
            // Automatic checks only when the interval has passed (never at all for «Никогда»): a launch alone is no reason.
            if (!manual && !previousSettings.isUpdateCheckDue(checkStartedAt)) return@launch

            val s = org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
            updateMessage = s.checkingChannel(s.releaseChannelLabel.lowercase())
            val result = dependencies.updateService.check(previousSettings.channel)
            val checkedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
            val checkedSettings = previousSettings.copy(lastCheckAtEpochMs = checkedAt).normalized()
            saveUpdateSettings(checkedSettings)
            result.fold(
                onSuccess = { info ->
                    updateCheckedThisLaunch = true
                    updateAvailable = info.takeIf { it.isUpdateAvailable && !it.isDownloaded(checkedSettings) }
                    if (manual || info.shouldShowOffer(previousSettings, checkedAt)) {
                        if (info.isDownloaded(checkedSettings)) {
                            updateOffer = null
                            updateMessage = s.latestAlreadyDownloaded(s.releaseChannelLabel)
                        } else if (info.isUpdateAvailable) {
                            // Auto checks only raise the banner; the sheet pops on a manual check.
                            if (manual) updateOffer = info
                            updateMessage = s.channelUpdateAvailable(s.releaseChannelLabel, info.version)
                        } else {
                            updateOffer = null
                            updateMessage = s.upToDate
                        }
                    } else {
                        updateOffer = null
                        updateMessage = null
                    }
                },
                onFailure = { error ->
                    updateMessage = error.message ?: s.updateCheckFailed
                }
            )
        }
    }

    fun downloadUpdate(info: AppUpdateInfo) {
        scope.launch {
            val s = org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
            updateProgress = 0f
            // With a delta published for this hop only a few MB are fetched and the installed jar is
            // patched in place; without one this is the full installer, as before.
            updateMessage = s.downloadingAsset(info.downloadAsset.name)
            val result = dependencies.updateInstaller.install(
                info,
                onStage = { stage ->
                    val title = when (stage.kind) {
                        UpdateStageKind.DownloadPatch -> s.updateStageDownloadPatch
                        UpdateStageKind.DownloadInstaller -> s.updateStageDownloadInstaller
                        UpdateStageKind.ApplyPatch -> s.updateStageApplyPatch
                        UpdateStageKind.Install -> s.updateStageInstall
                        UpdateStageKind.Restart -> s.updateStageRestart
                    }
                    updateMessage = s.updateStage(stage.step, stage.total, title)
                    updateProgress = 0f
                },
                onProgress = { progress -> updateProgress = progress }
            )
            updateMessage = result.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is DesktopUpdateOutcome.InstallerOpened -> outcome.message
                        is DesktopUpdateOutcome.RestartRequired -> outcome.message
                    }
                },
                onFailure = { error -> s.downloadFailed(error.message ?: s.updateCheckFailed) }
            )
            if (result.isSuccess) {
                saveUpdateSettings(
                    updateSettings.copy(lastSeenUpdateVersion = info.identity(), lastDownloadedUpdateVersion = null)
                )
                updateOffer = null
                updateAvailable = null
            }
            updateProgress = null
            // A staged delta only lands once this process is gone (it holds its own jar open), and
            // the swapper is already waiting on our PID — so shut down the way «Выход» does.
            if (result.getOrNull() is DesktopUpdateOutcome.RestartRequired) {
                quitApplication(dependencies)
            }
        }
    }

    fun postponeUpdate(info: AppUpdateInfo) {
        scope.launch {
            saveUpdateSettings(updateSettings.copy(lastSeenUpdateVersion = info.identity()))
            updateOffer = null
        }
    }

    LaunchedEffect(Unit) {
        org.olcbox.app.desktop.DesktopElevation.onRelaunchExit = { quitApplication(dependencies) }
        // Warm native core off the UI thread after window creation so first connect is instant.
        dependencies.vpnManager.warmUpNativeCoreAsync()
        val loaded = dependencies.updateSettingsStore.load()
        updateSettings = loaded
        dependencies.vpnManager.updateSocksProxySettings(dependencies.socksProxySettingsStore.load())
        if (WINDOWS_ELEVATED_START_ARGUMENT in args) {
            dependencies.homeViewModel.loadCurrentConfig {
                dependencies.homeViewModel.ToggleVpn()
            }
        }
        DesktopSingleInstance.linkArgument(args)?.let(::importLink)
        // Launch check, then re-check while the app sits in the tray; checkUpdate skips ticks until
        // the chosen interval (1–24 h) has passed.
        while (true) {
            checkUpdate(manual = false)
            kotlinx.coroutines.delay(AppUpdateSettings.CHECK_TICK_MS)
        }
    }

    // Copy confirmations posted from the sharedUI settings screens (Android shows them as Toasts).
    val sharedToast by org.olcbox.app.desktop.DesktopToast.message.collectAsState()
    LaunchedEffect(sharedToast) {
        sharedToast?.let {
            desktopNotice = it
            org.olcbox.app.desktop.DesktopToast.consume()
        }
    }

    LaunchedEffect(desktopNotice) {
        if (desktopNotice != null) {
            delay(1_800)
            desktopNotice = null
        }
    }

    val trayRussian = org.olcbox.app.ui.i18n.LocalizationState.effective ==
        org.olcbox.app.ui.i18n.AppLanguage.Russian
    val trayConnected = trayHomeState.isVpnConnected
    val trayLoading = trayHomeState.isVpnLoading
    // AWT tray menus can't render flag/emoji glyphs (they show as □□□), so keep only readable text.
    val trayLocationName = trayHomeState.selectedLocation?.fullName
        ?.filter { it.isLetterOrDigit() || it == ' ' || it in "-_.·()[]/" }
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val trayStatusText = when {
        trayConnected -> (if (trayRussian) "● Подключено" else "● Connected") +
            (trayLocationName?.let { " · $it" } ?: "")
        trayLoading -> if (trayRussian) "○ Подключение…" else "○ Connecting…"
        else -> if (trayRussian) "○ Отключено" else "○ Disconnected"
    }
    // java.awt.SystemTray only speaks the legacy XEmbed tray protocol on Linux, which most
    // Wayland-native panels (Noctalia, most GTK4/QtQuick shells) never implemented - the icon just
    // silently never appears there. Detect a StatusNotifierWatcher on the session bus and switch to
    // ComposeNativeTray (native SNI, drawn by the desktop's own panel) when one is present; AWT stays
    // the fallback for the older XEmbed-only panels ComposeNativeTray's Linux backend doesn't cover.
    val useSniTray = remember {
        System.getProperty("os.name").orEmpty().lowercase().contains("linux") && hasStatusNotifierWatcher()
    }

    if (useSniTray) {
        NativeTray(
            iconContent = {
                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        painter = painterResource("LinuxIcon.png"),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val badgeColor = when {
                            trayConnected -> Color(0xFF34C759)
                            trayLoading -> Color(0xFFFF9F0A)
                            else -> Color(0xFF8E8E93)
                        }
                        val d = size.minDimension * (13f / 32f)
                        val inset = size.minDimension * (1f / 32f)
                        val center = Offset(
                            size.width - d / 2f - inset,
                            size.height - d / 2f - inset,
                        )
                        drawCircle(color = Color(0, 0, 0, 180), radius = d / 2f + inset, center = center)
                        drawCircle(color = badgeColor, radius = d / 2f, center = center)
                    }
                }
            },
            tooltip = trayStatusText.removePrefix("● ").removePrefix("○ "),
            primaryAction = { isWindowVisible = true },
        ) {
            Item(
                label = when {
                    trayConnected -> if (trayRussian) "Подключено" else "Connected"
                    trayLoading -> if (trayRussian) "Подключение…" else "Connecting…"
                    else -> if (trayRussian) "Отключено" else "Disconnected"
                } + (trayLocationName?.let { " · $it" } ?: ""),
                isEnabled = false,
            )
            Divider()
            Item(
                label = if (trayRussian) "Открыть" else "Open",
                icon = Icons.Outlined.Home,
            ) { isWindowVisible = true }
            Item(
                label = when {
                    trayConnected || trayLoading -> if (trayRussian) "Отключиться" else "Disconnect"
                    else -> if (trayRussian) "Подключиться" else "Connect"
                },
                icon = Icons.Outlined.PowerSettingsNew,
                isEnabled = trayConnected || trayLoading || trayHomeState.canStartVpn,
            ) { handleVpnToggle() }
            Item(
                label = if (trayRussian) "Мой IP" else "My IP",
                icon = Icons.Outlined.Public,
            ) { showMyIpDialog = true }
            Item(
                label = if (trayRussian) "Бесплатные серверы" else "Free servers",
                icon = Icons.Outlined.Public,
            ) {
                isWindowVisible = true
                dependencies.homeViewModel.loadFreeServers(dependencies.settings.appBehavior.value.effectivePingParallelism(), dependencies.settings.appBehavior.value.freeServersLimit)
            }
            Item(
                label = if (trayRussian) "Горячая клавиша" else "Global hotkey",
                icon = Icons.Outlined.Keyboard,
            ) { hotkeyDialogVisible = true }
            Item(
                label = if (trayRussian) "Настройки" else "Settings",
                icon = Icons.Outlined.Settings,
            ) { isWindowVisible = true; showDesktopSettings = true }
            Divider()
            Item(
                label = if (trayRussian) "Выход" else "Quit",
                icon = Icons.Outlined.Close,
            ) { quitApplication(dependencies) }
        }
    }

    // Raw AWT tray icon so we can open OUR custom menu on RIGHT-click (Compose's Tray only exposes a
    // left-click action + a native right-click menu). Left-click shows/focuses the main window.
    val trayAnchor = remember { java.awt.Point(0, 0) }
    val awtTrayIcon = remember { mutableStateOf<java.awt.TrayIcon?>(null) }
    val trayBaseImage = remember { loadTrayBaseImage() }
    // Windows 10 cannot show the custom menu window below (undecorated + transparent Compose window:
    // the click only produced a blank taskbar button), so there the tray icon gets the OS's own menu.
    val useNativeTrayMenu = remember { !useSniTray && useNativeTrayMenu() }
    DisposableEffect(useSniTray) {
        if (useSniTray) return@DisposableEffect onDispose {}
        val systemTray = runCatching { java.awt.SystemTray.getSystemTray() }.getOrNull()
        var icon: java.awt.TrayIcon? = null
        if (systemTray != null) {
            val img = composeTrayImage(trayBaseImage, java.awt.Color(0x8E, 0x8E, 0x93))
                ?: runCatching {
                    java.awt.Toolkit.getDefaultToolkit()
                        .getImage(DesktopAppDependencies::class.java.getResource("/LinuxIcon.png"))
                }.getOrNull()
            if (img != null) {
                icon = java.awt.TrayIcon(img, "YPtun").apply {
                    isImageAutoSize = true
                    addMouseListener(object : java.awt.event.MouseAdapter() {
                        override fun mouseReleased(e: java.awt.event.MouseEvent) {
                            if (!useNativeTrayMenu && (e.isPopupTrigger || e.button == java.awt.event.MouseEvent.BUTTON3)) {
                                trayAnchor.setLocation(e.x, e.y)
                                trayMenuVisible = true
                            } else if (e.button == java.awt.event.MouseEvent.BUTTON1) {
                                isWindowVisible = true
                            }
                        }
                    })
                }
                runCatching { systemTray.add(icon) }
                awtTrayIcon.value = icon
            }
        }
        onDispose {
            icon?.let { ic -> runCatching { systemTray?.remove(ic) } }
            awtTrayIcon.value = null
        }
    }
    // The native menu (Windows 10): same entries as the custom one, rebuilt whenever a label changes.
    LaunchedEffect(
        awtTrayIcon.value, useNativeTrayMenu, trayStatusText, trayRussian, trayConnected, trayLoading,
        trayHomeState.canStartVpn,
    ) {
        if (!useNativeTrayMenu) return@LaunchedEffect
        val ic = awtTrayIcon.value ?: return@LaunchedEffect
        fun item(label: String, enabled: Boolean = true, action: () -> Unit) =
            java.awt.MenuItem(label).apply {
                isEnabled = enabled
                addActionListener { action() }
            }
        ic.popupMenu = java.awt.PopupMenu().apply {
            add(item(trayStatusText, enabled = false) {})
            addSeparator()
            add(item(if (trayRussian) "Открыть" else "Open") { isWindowVisible = true })
            add(
                item(
                    when {
                        trayConnected || trayLoading -> if (trayRussian) "Отключиться" else "Disconnect"
                        else -> if (trayRussian) "Подключиться" else "Connect"
                    },
                    enabled = trayConnected || trayLoading || trayHomeState.canStartVpn,
                ) { handleVpnToggle() }
            )
            add(item(if (trayRussian) "Мой IP" else "My IP") { showMyIpDialog = true })
            add(item(if (trayRussian) "Бесплатные серверы" else "Free servers") {
                isWindowVisible = true
                dependencies.homeViewModel.loadFreeServers(dependencies.settings.appBehavior.value.effectivePingParallelism(), dependencies.settings.appBehavior.value.freeServersLimit)
            })
            add(item(if (trayRussian) "Горячая клавиша" else "Global hotkey") { hotkeyDialogVisible = true })
            add(item(if (trayRussian) "Настройки" else "Settings") {
                isWindowVisible = true
                showDesktopSettings = true
            })
            addSeparator()
            add(item(if (trayRussian) "Выход" else "Quit") { quitApplication(dependencies) })
        }
    }
    // Keep the tray tooltip + status-dot color in sync with the connection state.
    LaunchedEffect(trayStatusText, trayConnected, trayLoading) {
        val ic = awtTrayIcon.value ?: return@LaunchedEffect
        ic.toolTip = trayStatusText.removePrefix("● ").removePrefix("○ ")
        val badge = when {
            trayConnected -> java.awt.Color(0x34, 0xC7, 0x59) // green
            trayLoading -> java.awt.Color(0xFF, 0x9F, 0x0A)   // amber
            else -> java.awt.Color(0x8E, 0x8E, 0x93)          // grey
        }
        composeTrayImage(trayBaseImage, badge)?.let { ic.image = it }
    }

    // Custom Steam-style tray menu: an undecorated, transparent, always-on-top Compose window anchored
    // at the cursor (clamped to the work area), themed like the app. Dismisses on focus loss or click.
    if (trayMenuVisible) {
        val trayDynamicTheme by dependencies.settings.dynamicTheme.collectAsState()
        Window(
            onCloseRequest = { trayMenuVisible = false },
            visible = true,
            undecorated = true,
            transparent = true,
            resizable = false,
            alwaysOnTop = true,
            focusable = true,
            state = rememberWindowState(size = DpSize(TRAY_MENU_WIDTH, TRAY_MENU_WINDOW_HEIGHT)),
        ) {
            LaunchedEffect(Unit) {
                runCatching {
                    val area = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                    // Anchor the menu's bottom-right near the click, clamped onto the work area.
                    val x = (trayAnchor.x - window.width)
                        .coerceIn(area.x, area.x + area.width - window.width)
                    val y = (trayAnchor.y - window.height - 4)
                        .coerceIn(area.y, area.y + area.height - window.height)
                    window.setLocation(x, y)
                    window.isAlwaysOnTop = true
                    window.toFront()
                    window.requestFocus()
                }
            }
            DisposableEffect(Unit) {
                val listener = object : java.awt.event.WindowFocusListener {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {}
                    override fun windowLostFocus(e: java.awt.event.WindowEvent?) {
                        trayMenuVisible = false
                    }
                }
                window.addWindowFocusListener(listener)
                onDispose { window.removeWindowFocusListener(listener) }
            }
            AppTheme(useDynamicColor = trayDynamicTheme) {
                // The window is deliberately taller than any menu can be, and the menu sits at its
                // BOTTOM edge — which is the edge anchored next to the tray icon. A fixed window
                // sized from hand-derived paddings kept cutting «Выход» off the bottom whenever a
                // location name, a longer translation or a different display scale made the content
                // taller than the arithmetic predicted. The surplus is transparent, so nothing shows;
                // clicking it dismisses the menu, exactly like clicking outside the window.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                        ) { trayMenuVisible = false },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    TrayMenu(
                        russian = trayRussian,
                        connected = trayConnected,
                        loading = trayLoading,
                        locationName = trayLocationName,
                        canToggle = trayConnected || trayLoading || trayHomeState.canStartVpn,
                        onOpen = { trayMenuVisible = false; isWindowVisible = true },
                        onToggle = { trayMenuVisible = false; handleVpnToggle() },
                        onMyIp = { trayMenuVisible = false; showMyIpDialog = true },
                        onFreeServers = {
                            trayMenuVisible = false
                            isWindowVisible = true
                            dependencies.homeViewModel.loadFreeServers(dependencies.settings.appBehavior.value.effectivePingParallelism(), dependencies.settings.appBehavior.value.freeServersLimit)
                        },
                        onHotkey = { trayMenuVisible = false; hotkeyDialogVisible = true },
                        onSettings = {
                            trayMenuVisible = false
                            isWindowVisible = true
                            showDesktopSettings = true
                        },
                        onQuit = {
                            trayMenuVisible = false
                            quitApplication(dependencies)
                        },
                    )
                }
            }
        }
    }

    // Picking «ТУННЕЛЬ» is the moment administrator rights are asked for — never before. The
    // portable build starts in proxy mode precisely so its first launch touches nothing; the mode is
    // therefore only persisted once the user has agreed to the restart, otherwise a dismissed UAC
    // prompt would leave the app sitting in a mode it cannot run.
    if (tunElevationPrompt) {
        val promptDynamic by dependencies.settings.dynamicTheme.collectAsState()
        val s = org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
        DesktopConfirmDialog(
            title = s.adminRightsTitle,
            message = s.tunNeedsAdminBody,
            confirmLabel = s.restartAsAdmin,
            dismissLabel = s.cancel,
            useDynamicColor = promptDynamic,
            onConfirm = {
                tunElevationPrompt = false
                dependencies.settings.selectConnectionMode(org.olcbox.app.vpn.AndroidConnectionMode.Tun)
                if (DesktopElevation.relaunchElevatedNow()) {
                    // The elevated copy is already waiting for our single-instance port.
                    quitApplication(dependencies)
                } else {
                    // UAC dismissed (or there is no launcher to relaunch, e.g. gradle :run): stay in
                    // the mode that actually works instead of a TUN that cannot come up.
                    dependencies.settings.selectConnectionMode(org.olcbox.app.vpn.AndroidConnectionMode.Proxy)
                    desktopNotice = s.adminRightsTitle
                }
            },
            onDismiss = { tunElevationPrompt = false },
        )
    }

    if (zapretElevationPrompt) {
        val promptDynamic by dependencies.settings.dynamicTheme.collectAsState()
        val s = org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
        val isRu = org.olcbox.app.ui.i18n.LocalizationState.effective ==
            org.olcbox.app.ui.i18n.AppLanguage.Russian
        DesktopConfirmDialog(
            title = s.adminRightsTitle,
            message = if (isRu) {
                "Для работы Zapret (драйвер WinDivert и системный обход DPI) требуются права администратора. YPtun перезапустится, запросит их и сразу подключится. Без прав работает только базовый прокси."
            } else {
                "Zapret needs administrator rights on Windows for the WinDivert driver and full DPI bypass. YPtun will restart, ask for them, and connect automatically. Without admin rights only basic proxy mode runs."
            },
            confirmLabel = s.restartAsAdmin,
            dismissLabel = if (isRu) "Без прав" else "Without admin",
            useDynamicColor = promptDynamic,
            onConfirm = {
                zapretElevationPrompt = false
                scope.launch {
                    val active = dependencies.locationsRepository.getActiveLocation()
                    if (active != null &&
                        active.location.engine == org.olcbox.app.data.model.EngineType.Zapret &&
                        active.location.zapret?.rootMode != true
                    ) {
                        val updatedZapret = (active.location.zapret ?: org.olcbox.app.data.model.ZapretConfig())
                            .copy(rootMode = true)
                        dependencies.locationsRepository.saveLocation(
                            active.storageId,
                            active.location.copy(zapret = updatedZapret)
                        )
                    }
                    if (DesktopElevation.relaunchElevatedNow(autoConnect = true)) {
                        quitApplication(dependencies)
                    } else {
                        zapretElevationDeclined = true
                        desktopNotice = s.adminRightsTitle
                        dependencies.homeViewModel.ToggleVpn()
                    }
                }
            },
            onDismiss = {
                zapretElevationPrompt = false
                zapretElevationDeclined = true
                dependencies.homeViewModel.ToggleVpn()
            },
        )
    }

    // Another VPN client is running and will fight us for the adapter / the system proxy.
    val vpnConflict by dependencies.vpnManager.vpnConflict.collectAsState()
    vpnConflict?.let { conflict ->
        val conflictDynamic by dependencies.settings.dynamicTheme.collectAsState()
        val s = org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
        DesktopConfirmDialog(
            title = s.otherVpnDetectedTitle,
            message = s.otherVpnDetectedBody(conflict.names.joinToString(", ")),
            confirmLabel = s.closeOtherVpn,
            dismissLabel = s.connectAnyway,
            useDynamicColor = conflictDynamic,
            onConfirm = { conflict.close() },
            onDismiss = { conflict.ignore() },
        )
    }

    if (hotkeyDialogVisible) {
        val hkDynamic by dependencies.settings.dynamicTheme.collectAsState()
        HotkeyCaptureDialog(
            russian = trayRussian,
            current = hotkeyBinding,
            useDynamicColor = hkDynamic,
            onSave = {
                hotkeyBinding = it
                saveHotkeyBinding(it)
                hotkeyDialogVisible = false
            },
            onDismiss = { hotkeyDialogVisible = false },
        )
    }

    if (showMyIpDialog) {
        val ipDynamic by dependencies.settings.dynamicTheme.collectAsState()
        MyIpDialog(
            russian = trayRussian,
            connected = trayConnected,
            useDynamicColor = ipDynamic,
            fetchIp = { dependencies.vpnManager.checkExitIp() },
            onDismiss = { showMyIpDialog = false },
        )
    }

    val windowState = rememberWindowState(width = 1100.dp, height = 720.dp)

    // Ctrl+V (Cmd+V) imports a config link from the clipboard from anywhere in the app — the desktop
    // equivalent of the "Вставить ссылку" button, which was the ONLY way in. Declared before the
    // Window so the key handler can call it.
    fun importFromClipboard() {
        dependencies.homeViewModel.onPasteFromClipboard(
            onComplete = {
                dependencies.locationViewModel.loadLocations {
                    dependencies.homeViewModel.loadCurrentConfig()
                }
                desktopNotice = strings().importedFromClipboard
            },
            onError = { message -> desktopNotice = message }
        )
    }

    Window(
        title = "YPtun",
        icon = painterResource("LinuxIcon.png"),
        visible = isWindowVisible,
        state = windowState,
        // Tiling window managers (niri, Sway, Hyprland) commonly key their auto-float heuristic off
        // this flag — without it the app's fixed-size window gets tiled into whatever slot is next,
        // instead of floating at its intended size.
        //
        // Но ТОЛЬКО под тайлингом: окно на самом деле не фиксированное. От 700 dp по ширине
        // включается широкая раскладка (isWideWindow ниже — список локаций уезжает в левую панель),
        // и при resizable=false до неё уже никак не дотянуться — фича становится недостижимой на
        // всех платформах разом. Поэтому размер фиксируем там, где это чинит проблему, и оставляем
        // как было везде, где её нет.
        resizable = !isTilingCompositor(),
        onCloseRequest = {
            isWindowVisible = false
        },
        // onKeyEvent (not onPreviewKeyEvent): a focused text field consumes Ctrl+V for its own paste
        // first, so editing a config still works and the shortcut only fires when nothing else wants it.
        onKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown && isPasteShortcut(event)) {
                importFromClipboard()
                true
            } else {
                false
            }
        },
    ) {
        window.minimumSize = Dimension(350, 600)

        // Old GPUs (Radeon HD 7950) can leave this window plain white with no error: if it stays blank,
        // switch to software rendering and restart (see DesktopRender).
        LaunchedEffect(Unit) {
            org.olcbox.app.desktop.DesktopRender.watch(window) {
                if (org.olcbox.app.desktop.DesktopRender.relaunch()) quitApplication(dependencies)
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                dependencies.close()
            }
        }

        // A second launch hands its "show yourself" (and deep link, if any) here instead of starting a duplicate.
        DisposableEffect(Unit) {
            showWindowRequest = { link ->
                isWindowVisible = true
                runCatching {
                    window.isVisible = true
                    if (window.state == java.awt.Frame.ICONIFIED) window.state = java.awt.Frame.NORMAL
                    window.toFront()
                    window.requestFocus()
                }
                link?.let(::importLink)
            }
            onDispose { showWindowRequest = null }
        }

        val dynamicTheme by dependencies.settings.dynamicTheme.collectAsState()
        val lightTheme by dependencies.settings.lightTheme.collectAsState()

        AppTheme(useDynamicColor = dynamicTheme) {
            // The AWT frame under the Compose surface is white by default; it is what shows during a
            // resize and for the frame or two before Skia has drawn. Keep it on the theme colour.
            PaintNativeWindowBackground(window, MaterialTheme.colorScheme.background)
            val logs by dependencies.homeViewModel.logs.collectAsState()
            val homeState by dependencies.homeViewModel.state.collectAsState()
            val socksProxySettings by dependencies.vpnManager.socksProxySettings.collectAsState()
            val mainConnectionMode by dependencies.settings.connectionMode.collectAsState()
            val mainRouting by dependencies.settings.routing.collectAsState()
            // Drives the locations list exactly like AndroidMainScreen: collapsed/pinned/ping-sorted
            // subscription groups, folders, two-column layout, the "Авто" button… Without it the
            // desktop list silently ran on the parameter defaults (nothing ever collapsed).
            val appBehavior by dependencies.settings.appBehavior.collectAsState()
            val telegramProxyState by dependencies.telegramProxy.state.collectAsState()
            // The Telegram-over-WARP proxy follows its toggle, including across restarts (it is
            // deliberately independent of the VPN connection state).
            LaunchedEffect(appBehavior.telegramProxyEnabled) {
                if (appBehavior.telegramProxyEnabled) {
                    dependencies.telegramProxy.start()
                } else {
                    dependencies.telegramProxy.stop()
                }
            }
            // Happ-style wide layout: with enough window width the locations move to a left pane.
            val isWideWindow = windowState.size.width >= 700.dp

            fun reloadLocationsAfterImport(onComplete: () -> Unit = {}) {
                dependencies.locationViewModel.loadLocations {
                    dependencies.homeViewModel.loadCurrentConfig(onComplete)
                }
            }

            // The locations list reads these appearance settings through CompositionLocals, exactly
            // like AndroidMainScreen provides them. Desktop never did, so every one of them silently
            // ran on the CompositionLocal default: "speed on home", "subscription expiry", "alive
            // count", "hide endpoint when a description exists" and the ping-result format were all
            // dead toggles (the ping default even disagreed with AppBehaviorSettings').
            val liveSpeed by dependencies.vpnManager.speed.collectAsState()
            androidx.compose.runtime.CompositionLocalProvider(
                org.olcbox.app.ui.features.locations.components.LocalPingResultDisplay provides
                    appBehavior.pingResultDisplay,
                org.olcbox.app.ui.features.locations.components.LocalShowSubscriptionExpiry provides
                    appBehavior.showSubscriptionExpiry,
                org.olcbox.app.ui.features.locations.components.LocalShowSubscriptionAliveCount provides
                    appBehavior.showSubscriptionAliveCount,
                org.olcbox.app.ui.features.locations.components.LocalShowPingControls provides
                    appBehavior.showPingControls,
                org.olcbox.app.ui.features.locations.components.LocalAllowConfigEditing provides
                    appBehavior.allowConfigEditing,
                org.olcbox.app.ui.features.locations.components.LocalShowSubscriptionDescription provides
                    appBehavior.showSubscriptionDescription,
                org.olcbox.app.ui.features.locations.components.LocalSubscriptionDescriptionLines provides
                    appBehavior.subscriptionDescriptionLines,
                org.olcbox.app.ui.features.locations.components.LocalShowSubscriptionIcons provides
                    appBehavior.showSubscriptionIcons,
                org.olcbox.app.ui.features.locations.components.LocalHideEndpointWhenDescription provides
                    appBehavior.hideEndpointWhenDescription,
                org.olcbox.app.ui.features.locations.components.LocalConnectedSpeed provides
                    (if (appBehavior.showSpeedOnHome && homeState.isVpnConnected) liveSpeed else null),
            ) {
            // Compose Desktop windows have no background of their own: the AWT frame is bare white
            // until Skia paints, and any frame where the content is not fully opaque — every screen
            // crossfade, every sheet that fades in — shows that white through. Painting the theme
            // background here is what turns those into proper transitions instead of a flash.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                OlcboxAppContent(
                    homeViewModel = dependencies.homeViewModel,
                    onExitClick = { quitApplication(dependencies) },
                    appBehavior = appBehavior,
                    onAppBehaviorChanged = dependencies.settings::setAppBehavior,
                    onShareSubscriptionRequested = { url ->
                        sharePayload = strings().subscriptionQr to ConfigShareService.subscriptionQrText(url)
                    },
                    locationViewModel = dependencies.locationViewModel,
                    currentScreen = currentScreen,
                    onNavigate = { screen ->
                        currentScreen = screen
                    },
                    onToggleClick = {
                        handleVpnToggle()
                    },
                    onImportFileRequested = {
                        chooseConfigFile(window)?.let { file ->
                            dependencies.homeViewModel.onFileSelected(file) {
                                reloadLocationsAfterImport()
                            }
                        }
                    },
                    onImportTextRequested = { text, onImported, onError ->
                        dependencies.homeViewModel.onImportFullConfig(
                            rawText = text,
                            onComplete = { reloadLocationsAfterImport(onImported) },
                            onError = onError
                        )
                    },
                    onImportFromClipboardRequested = { onImported, onError ->
                        dependencies.homeViewModel.onPasteFromClipboard(
                            onComplete = {
                                reloadLocationsAfterImport(onImported)
                            },
                            onError = onError
                        )
                    },
                    // Seven taps on the version line unlock the experimental engines — on Android
                    // since forever, on the PC the tap did nothing.
                    onUnlockExperimental = {
                        if (!appBehavior.experimentalUnlocked) {
                            dependencies.settings.setAppBehavior(
                                appBehavior.copy(experimentalUnlocked = true)
                            )
                            desktopNotice = strings().experimentalUnlocked
                        }
                    },
                    updateAvailable = updateAvailable != null,
                    onUpdateClick = { updateAvailable?.let { updateOffer = it } },
                    // No camera on a PC: the desktop equivalent of «сканировать QR» is picking a
                    // screenshot / photo of one and decoding it.
                    onScanQrRequested = {
                        val s = strings()
                        chooseImageFile(window)?.let { file ->
                            val text = org.olcbox.app.desktop.decodeQrImage(file)
                            if (text.isNullOrBlank()) {
                                desktopNotice = s.qrNotRecognized
                            } else {
                                dependencies.homeViewModel.onImportFullConfig(
                                    rawText = text,
                                    onComplete = {
                                        reloadLocationsAfterImport { desktopNotice = s.qrImported }
                                    },
                                    onError = { msg -> desktopNotice = msg }
                                )
                            }
                        }
                    },
                    onCopyConfigRequested = {
                        dependencies.homeViewModel.onCopyFullConfigClicked()
                    },
                    onShareLocationRequested = { config ->
                        sharePayload = strings().locationQr to ConfigShareService.shareLink(config, appBehavior.shareUniversalLink)
                    },
                    onSaveLogsRequested = { onSaved, onError ->
                        chooseSaveFile(
                            owner = window,
                            defaultName = dependencies.homeViewModel.suggestedLogsFileName()
                        )?.let { file ->
                            dependencies.homeViewModel.onSaveLogsToFile(
                                target = file,
                                onSaved = onSaved,
                                onError = onError
                            )
                        }
                    },
                    showAppSettingsButton = true,
                    showSplitTunnelingButton = false,
                    canScanQr = false,
                    onAppSettingsClick = { showDesktopSettings = true },
                    onSplitTunnelingClick = {},
                    confirmBeforeDelete = appBehavior.confirmBeforeDelete,
                    allowVpsAutoInstall = !appBehavior.hideSshInstall,
                    pingParallelism = appBehavior.effectivePingParallelism(),
                    freeServersLimit = appBehavior.freeServersLimit,
                    collapsedGroups = appBehavior.collapsedSubscriptionGroups,
                    pinnedGroups = appBehavior.pinnedSubscriptionGroups,
                    pingSortedGroups = appBehavior.pingSortedSubscriptionGroups,
                    pingSortDescendingGroups = appBehavior.pingSortDescendingSubscriptionGroups,
                    pinnedCustomLocations = appBehavior.pinnedCustomLocations,
                    customLocationsPingSorted = appBehavior.customLocationsPingSorted,
                    customLocationsPingSortDescending = appBehavior.customLocationsPingSortDescending,
                    twoColumns = appBehavior.twoColumnLayout,
                    showAutoButton = appBehavior.showAutoButton,
                    showGroupAutoPick = appBehavior.showGroupAutoPick,
                    onToggleGroupCollapsed = { key ->
                        val current = appBehavior.collapsedSubscriptionGroups
                        val updated = if (key in current) current - key else current + key
                        dependencies.settings.setAppBehavior(
                            appBehavior.copy(collapsedSubscriptionGroups = updated)
                        )
                    },
                    onSubscriptionKeyChanged = { oldKey, newKey ->
                        dependencies.settings.setAppBehavior(appBehavior.withSubscriptionKeyRenamed(oldKey, newKey))
                    },
                    onToggleGroupPinned = { key ->
                        val current = appBehavior.pinnedSubscriptionGroups
                        val updated = if (key in current) current - key else current + key
                        dependencies.settings.setAppBehavior(
                            appBehavior.copy(pinnedSubscriptionGroups = updated)
                        )
                    },
                    onToggleGroupPingSort = { key ->
                        // Cycle: off → ascending → descending → off (same as Android).
                        val sorted = appBehavior.pingSortedSubscriptionGroups
                        val desc = appBehavior.pingSortDescendingSubscriptionGroups
                        dependencies.settings.setAppBehavior(
                            when {
                                key !in sorted -> appBehavior.copy(
                                    pingSortedSubscriptionGroups = sorted + key,
                                    pingSortDescendingSubscriptionGroups = desc - key,
                                )
                                key !in desc -> appBehavior.copy(
                                    pingSortDescendingSubscriptionGroups = desc + key
                                )
                                else -> appBehavior.copy(
                                    pingSortedSubscriptionGroups = sorted - key,
                                    pingSortDescendingSubscriptionGroups = desc - key,
                                )
                            }
                        )
                    },
                    onToggleCustomLocationPinned = { id ->
                        val current = appBehavior.pinnedCustomLocations
                        val updated = if (id in current) current - id else current + id
                        dependencies.settings.setAppBehavior(
                            appBehavior.copy(pinnedCustomLocations = updated)
                        )
                    },
                    onToggleCustomLocationsPingSort = {
                        dependencies.settings.setAppBehavior(
                            when {
                                !appBehavior.customLocationsPingSorted -> appBehavior.copy(
                                    customLocationsPingSorted = true,
                                    customLocationsPingSortDescending = false,
                                )
                                !appBehavior.customLocationsPingSortDescending ->
                                    appBehavior.copy(customLocationsPingSortDescending = true)
                                else -> appBehavior.copy(
                                    customLocationsPingSorted = false,
                                    customLocationsPingSortDescending = false,
                                )
                            }
                        )
                    },
                    customGroups = appBehavior.customGroups,
                    onCreateFolder = { name, memberKeys ->
                        val folder = org.olcbox.app.data.model.CustomGroup(
                            id = "folder_${kotlin.random.Random.nextInt(100_000, 999_999)}",
                            name = name,
                            members = memberKeys
                        )
                        // Keep each item in only one folder.
                        val cleaned = appBehavior.customGroups.map { g ->
                            g.copy(members = g.members - memberKeys.toSet())
                        }
                        dependencies.settings.setAppBehavior(
                            appBehavior.copy(customGroups = cleaned + folder)
                        )
                    },
                    onRenameFolder = { id, name ->
                        val updated = appBehavior.customGroups.map {
                            if (it.id == id) it.copy(name = name) else it
                        }
                        dependencies.settings.setAppBehavior(appBehavior.copy(customGroups = updated))
                    },
                    onDeleteFolder = { id ->
                        dependencies.settings.setAppBehavior(
                            appBehavior.copy(customGroups = appBehavior.customGroups.filterNot { it.id == id })
                        )
                    },
                    onAddToFolder = { id, memberKeys ->
                        val keySet = memberKeys.toSet()
                        val updated = appBehavior.customGroups.map { g ->
                            when (g.id) {
                                id -> g.copy(members = (g.members + memberKeys).distinct())
                                else -> g.copy(members = g.members - keySet)
                            }
                        }
                        dependencies.settings.setAppBehavior(appBehavior.copy(customGroups = updated))
                    },
                    onRemoveFromFolder = { memberKeys ->
                        val keySet = memberKeys.toSet()
                        val updated = appBehavior.customGroups.map { it.copy(members = it.members - keySet) }
                        dependencies.settings.setAppBehavior(appBehavior.copy(customGroups = updated))
                    },
                    onToggleFolderPinned = { id ->
                        val updated = appBehavior.customGroups.map {
                            if (it.id == id) it.copy(pinned = !it.pinned) else it
                        }
                        dependencies.settings.setAppBehavior(appBehavior.copy(customGroups = updated))
                    },
                    onToggleFolderCollapsed = { id ->
                        val updated = appBehavior.customGroups.map {
                            if (it.id == id) it.copy(collapsed = !it.collapsed) else it
                        }
                        dependencies.settings.setAppBehavior(appBehavior.copy(customGroups = updated))
                    },
                    isTunnelMode = mainConnectionMode == org.olcbox.app.vpn.AndroidConnectionMode.Tun,
                    onSelectTunnelMode = { tunnel ->
                        val mode = if (tunnel) org.olcbox.app.vpn.AndroidConnectionMode.Tun else org.olcbox.app.vpn.AndroidConnectionMode.Proxy
                        if (needsElevationFor(mode)) {
                            tunElevationPrompt = true
                        } else {
                            dependencies.settings.selectConnectionMode(mode)
                            if (homeState.isVpnConnected || homeState.isVpnLoading) {
                                dependencies.homeViewModel.restartVpnIfRunning()
                            }
                        }
                    },
                    routingRules = mainRouting,
                    onRoutingRulesChanged = { rules ->
                        dependencies.settings.setRouting(rules)
                        if (homeState.isVpnConnected || homeState.isVpnLoading) {
                            dependencies.homeViewModel.restartVpnIfRunning()
                        }
                    },
                    wideLayout = isWideWindow,
                    extraConnectContent = {
                        DesktopModeSwitch(
                            mode = mainConnectionMode,
                            onModeSelected = { mode ->
                                if (needsElevationFor(mode)) {
                                    tunElevationPrompt = true
                                } else {
                                    dependencies.settings.selectConnectionMode(mode)
                                    if (homeState.isVpnConnected || homeState.isVpnLoading) {
                                        dependencies.homeViewModel.restartVpnIfRunning()
                                    }
                                }
                            }
                        )
                    }
                )

                if (showDesktopSettings) {
                    // The full Android settings UI, ported to the JVM: routing rules + Happ
                    // routing profiles, traffic, theme colors, language, ping, experimental, etc.
                    val routing by dependencies.settings.routing.collectAsState()
                    val routingProfilesState by dependencies.settings.routingProfiles.collectAsState()
                    val trafficSettings by dependencies.settings.traffic.collectAsState()
                    val geoUpdateStatus by dependencies.settings.geoUpdateStatus.collectAsState()
                    val language by dependencies.settings.language.collectAsState()
                    val connectionMode by dependencies.settings.connectionMode.collectAsState()
                    val splitTunnelSettings by dependencies.settings.splitTunnel.collectAsState()
                    val installedApps = remember(showDesktopSettings) { dependencies.settings.installedApps() }
                    var hwid by remember { mutableStateOf("") }
                    LaunchedEffect(Unit) {
                        hwid = runCatching { dependencies.locationsRepository.getDeviceIdentity() }.getOrDefault("")
                    }

                    AppSettingsSheet(
                        selectedMode = connectionMode,
                        proxySettings = AndroidSocksProxySettings(
                            host = socksProxySettings.host,
                            port = socksProxySettings.port,
                            username = socksProxySettings.username,
                            password = socksProxySettings.password,
                            secured = socksProxySettings.secured
                        ),
                        splitTunnelSettings = splitTunnelSettings,
                        installedApps = installedApps,
                        logs = logs,
                        dynamicThemeEnabled = dynamicTheme,
                        lightThemeEnabled = lightTheme,
                        hwid = hwid,
                        routing = routing,
                        onRoutingChanged = dependencies.settings::setRouting,
                        routingProfilesState = routingProfilesState,
                        geoUpdateStatus = geoUpdateStatus,
                        onRoutingProfileSaved = { dependencies.settings.saveRoutingProfile(it) },
                        onRoutingProfileDeleted = dependencies.settings::deleteRoutingProfile,
                        onGlobalRoutingProfileChanged = dependencies.settings::setGlobalRoutingProfile,
                        onRoutingProfileLinkImported = dependencies.settings::importRoutingProfileLink,
                        onGeoSourcesChanged = dependencies.settings::setGeoSources,
                        onUpdateGeoNow = dependencies.settings::updateGeoAssetsNow,
                        trafficSettings = trafficSettings,
                        onTrafficChanged = dependencies.settings::setTrafficSettings,
                        appBehavior = appBehavior,
                        onAppBehaviorChanged = dependencies.settings::setAppBehavior,
                        telegramProxyState = telegramProxyState,
                        language = language,
                        onLanguageChanged = dependencies.settings::setLanguage,
                        updateSettings = updateSettings,
                        updateStatusText = updateMessage,
                        updateDownloadProgress = updateProgress,
                        subscriptions = desktopSubscriptionItems(dependencies.locationViewModel.locations.toList()),
                        enabled = !homeState.isVpnLoading,
                        isConnectionActive = homeState.isVpnConnected,
                        onDismiss = { showDesktopSettings = false },
                        onCopyConfigClick = {
                            dependencies.homeViewModel.onCopyFullConfigClicked()
                            desktopNotice = strings().configCopied
                        },
                        onSaveLogsClick = {
                            chooseSaveFile(
                                owner = window,
                                defaultName = dependencies.homeViewModel.suggestedLogsFileName()
                            )?.let { file ->
                                dependencies.homeViewModel.onSaveLogsToFile(
                                    target = file,
                                    onSaved = { message -> updateMessage = message },
                                    onError = { message -> updateMessage = message }
                                )
                            }
                        },
                        onShareLogsClick = {
                            dependencies.homeViewModel.onShareLogs(
                                onShared = { message -> updateMessage = message },
                                onError = { message -> updateMessage = message }
                            )
                        },
                        onUpdateIntervalSelected = { hours ->
                            scope.launch {
                                saveUpdateSettings(updateSettings.copy(intervalHours = hours))
                            }
                        },
                        onCheckUpdatesClick = { checkUpdate(manual = true) },
                        onSubscriptionShareClick = { url ->
                            sharePayload = strings().subscriptionQr to
                                ConfigShareService.subscriptionQrText(url)
                        },
                        onSubscriptionRefreshClick = { url ->
                            dependencies.homeViewModel.refreshSubscription(url) { updatedCount ->
                                reloadLocationsAfterImport {
                                    dependencies.homeViewModel.restartVpnIfRunning()
                                    updateMessage = if (updatedCount > 0) {
                                        strings().subscriptionUpdated
                                    } else {
                                        strings().subscriptionNotUpdated
                                    }
                                }
                            }
                        },
                        onDynamicThemeChanged = dependencies.settings::setDynamicTheme,
                        onLightThemeChanged = dependencies.settings::setLightTheme,
                        onAccentColorSelected = dependencies.settings::setAccentColor,
                        onTextColorSelected = dependencies.settings::setTextColor,
                        onBackgroundColorSelected = dependencies.settings::setBackgroundColor,
                        onColoredPingChanged = dependencies.settings::setColoredPingByLatency,
                        onAnimatedGlowChanged = dependencies.settings::setAnimatedConnectGlow,
                        onNewYearThemeChanged = dependencies.settings::setNewYearTheme,
                        onModeSelected = { mode ->
                            if (needsElevationFor(mode)) {
                                tunElevationPrompt = true
                            } else {
                                dependencies.settings.selectConnectionMode(mode)
                                if (homeState.isVpnConnected) {
                                    dependencies.homeViewModel.restartVpnIfRunning()
                                }
                            }
                        },
                        onProxySettingsSaved = { host, username, password, port ->
                            val newSettings = socksProxySettings.copy(
                                host = host,
                                port = port,
                                username = username,
                                password = password
                            ).normalized()
                            dependencies.vpnManager.updateSocksProxySettings(newSettings)
                            scope.launch {
                                dependencies.socksProxySettingsStore.save(newSettings)
                            }
                            desktopNotice = "SOCKS proxy saved"
                            if (homeState.isVpnConnected) {
                                dependencies.homeViewModel.restartVpnIfRunning()
                            }
                        },
                        onSecuredProxyChanged = { on ->
                            // Turning it off drops the credentials and moves the listener to the
                            // standard proxy port (normalized() does both); turning it on seeds a
                            // password so the form isn't empty.
                            val newSettings = socksProxySettings.copy(
                                secured = on,
                                password = socksProxySettings.password.ifBlank {
                                    if (on) generateDesktopProxyPassword() else ""
                                }
                            ).normalized()
                            dependencies.vpnManager.updateSocksProxySettings(newSettings)
                            scope.launch {
                                dependencies.socksProxySettingsStore.save(newSettings)
                            }
                            if (homeState.isVpnConnected) {
                                dependencies.homeViewModel.restartVpnIfRunning()
                            }
                        },
                        onUnsecuredPortSaved = { port ->
                            val newSettings = socksProxySettings.copy(customPort = port).normalized()
                            dependencies.vpnManager.updateSocksProxySettings(newSettings)
                            scope.launch {
                                dependencies.socksProxySettingsStore.save(newSettings)
                            }
                            desktopNotice = "SOCKS port saved"
                            if (homeState.isVpnConnected) {
                                dependencies.homeViewModel.restartVpnIfRunning()
                            }
                        },
                        onProxyPasswordRegenerated = {
                            val newSettings = socksProxySettings.copy(
                                password = generateDesktopProxyPassword()
                            ).normalized()
                            dependencies.vpnManager.updateSocksProxySettings(newSettings)
                            scope.launch {
                                dependencies.socksProxySettingsStore.save(newSettings)
                            }
                            desktopNotice = "Password regenerated"
                            if (homeState.isVpnConnected) {
                                dependencies.homeViewModel.restartVpnIfRunning()
                            }
                        },
                        onSplitTunnelModeSelected = { mode ->
                            dependencies.settings.selectSplitTunnelMode(mode)
                            if (homeState.isVpnConnected) dependencies.homeViewModel.restartVpnIfRunning()
                        },
                        onSplitTunnelAppToggled = { list, processName ->
                            dependencies.settings.toggleSplitTunnelApp(list, processName)
                            if (homeState.isVpnConnected) dependencies.homeViewModel.restartVpnIfRunning()
                        },
                        onSplitTunnelAppsSelected = { list, processes ->
                            dependencies.settings.setSplitTunnelApps(list, processes)
                            if (homeState.isVpnConnected) dependencies.homeViewModel.restartVpnIfRunning()
                        }
                    )
                }

                // A VK-TURN location without a VK call link cannot connect; Android asks for one
                // here, desktop used to just fail silently.
                homeState.vkTurnLinkPrompt?.let { prompt ->
                    org.olcbox.app.ui.components.VkTurnLinkPromptDialog(
                        locationName = prompt.locationName,
                        onLater = { dependencies.homeViewModel.dismissVkTurnLinkPrompt() },
                        onNext = { link ->
                            dependencies.homeViewModel.submitVkTurnLink(prompt.storageId, link)
                        }
                    )
                }

                updateOffer?.let { info ->
                    ApplicationUpdateOfferSheet(
                        info = info,
                        statusText = updateMessage,
                        downloadProgress = updateProgress,
                        onLater = { postponeUpdate(info) },
                        onDownload = { downloadUpdate(info) },
                        onManual = {
                            org.olcbox.app.desktop.DesktopUriLauncher.open(info.htmlUrl)
                            updateOffer = null
                        }
                    )
                }

                sharePayload?.let { (title, payload) ->
                    DesktopConfigShareOverlay(
                        title = title,
                        payload = payload,
                        onCopy = {
                            dependencies.configImporter.copyToClipboard(payload)
                            desktopNotice = strings().copied
                        },
                        onDismiss = {
                            sharePayload = null
                        }
                    )
                }

                desktopNotice?.let { notice ->
                    DesktopNotice(
                        text = notice,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                    )
                }
            }
            } // CompositionLocalProvider (locations-list appearance settings)
        }
    }
}

/**
 * True for Ctrl+V / Cmd+V.
 *
 * Matching on [Key.V] alone is not enough: Compose derives `Key` from the AWT key code, which under a
 * non-Latin keyboard layout can be the code of the character the key produces rather than the Latin
 * legend on it. So also accept the AWT extended key code, which stays VK_V for the physical key.
 */
private fun isPasteShortcut(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
    if (!event.isCtrlPressed && !event.isMetaPressed) return false
    if (event.key == Key.V) return true
    val awt = event.awtEventOrNull ?: return false
    return awt.keyCode == java.awt.event.KeyEvent.VK_V ||
        awt.extendedKeyCode.toInt() == java.awt.event.KeyEvent.VK_V
}

/**
 * The desktop "Режим: Прокси | Туннель" switch shown right on the home screen (under the start
 * button). Proxy = PAC system proxy (no admin needed); Tunnel = TUN via wintun (asks for admin).
 * Switching while connected restarts the tunnel in the new mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesktopModeSwitch(
    mode: org.olcbox.app.vpn.AndroidConnectionMode,
    onModeSelected: (org.olcbox.app.vpn.AndroidConnectionMode) -> Unit
) {
    val isRussian = org.olcbox.app.ui.i18n.LocalizationState.effective == org.olcbox.app.ui.i18n.AppLanguage.Russian
    val proxyLabel = if (isRussian) "ПРОКСИ" else "PROXY"
    val tunLabel = if (isRussian) "ТУННЕЛЬ" else "TUNNEL"

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (isRussian) "Режим" else "Mode",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        SingleChoiceSegmentedButtonRow {
            SegmentedButton(
                selected = mode == org.olcbox.app.vpn.AndroidConnectionMode.Proxy,
                onClick = { onModeSelected(org.olcbox.app.vpn.AndroidConnectionMode.Proxy) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                label = { Text(proxyLabel, fontSize = 12.sp) }
            )
            SegmentedButton(
                selected = mode == org.olcbox.app.vpn.AndroidConnectionMode.Tun,
                onClick = { onModeSelected(org.olcbox.app.vpn.AndroidConnectionMode.Tun) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                label = { Text(tunLabel, fontSize = 12.sp) }
            )
        }
    }
}

@Composable
private fun DesktopConfigShareOverlay(
    title: String,
    payload: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = org.olcbox.app.ui.i18n.LocalStrings.current
    var copied by remember(payload) { mutableStateOf(false) }
    val qrMatrix = remember(payload) {
        runCatching {
            MultiFormatWriter().encode(payload, BarcodeFormat.QR_CODE, 128, 128)
        }.getOrNull()
    }

    Popup(
        alignment = Alignment.Center,
        onDismissRequest = onDismiss
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.28f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            val noOpInteraction = remember { MutableInteractionSource() }

            Surface(
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = 440.dp)
                    .clickable(
                        interactionSource = noOpInteraction,
                        indication = null,
                        onClick = {}
                    ),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 12.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = title,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (copied) s.copied else s.shareScanOrCopy,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    }

                    if (qrMatrix == null) {
                        Text(
                            text = s.qrTooLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    } else {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(240.dp),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White,
                        ) {
                            DesktopQrCode(
                                matrix = qrMatrix,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        SelectionContainer {
                            Text(
                                text = payload,
                                modifier = Modifier.padding(14.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(s.closeAction)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                onCopy()
                                copied = true
                            }
                        ) {
                            Text(s.copy)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopQrCode(
    matrix: BitMatrix,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(Color.White)
        val cellSize = min(size.width / matrix.width, size.height / matrix.height)
        val qrWidth = cellSize * matrix.width
        val qrHeight = cellSize * matrix.height
        val left = (size.width - qrWidth) / 2f
        val top = (size.height - qrHeight) / 2f

        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(left + x * cellSize, top + y * cellSize),
                        size = Size(cellSize, cellSize)
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopNotice(
    text: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            color = MaterialTheme.colorScheme.inverseOnSurface,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun DesktopSocksProxySettings.toApplicationSocksProxySettings(): ApplicationSocksProxySettings {
    return ApplicationSocksProxySettings(
        host = host,
        port = port,
        username = username,
        password = password
    )
}

private fun generateDesktopProxyPassword(length: Int = 24): String {
    val random = SecureRandom()
    return buildString(length) {
        repeat(length) {
            append(DESKTOP_PROXY_PASSWORD_ALPHABET[random.nextInt(DESKTOP_PROXY_PASSWORD_ALPHABET.length)])
        }
    }
}

private const val DESKTOP_PROXY_PASSWORD_ALPHABET =
    "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

private fun desktopSubscriptionItems(items: List<LocationItem>): List<SubscriptionShareItem> {
    return items
        .mapNotNull { item ->
            val url = item.subscriptionUrl
                ?.trim()
                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: return@mapNotNull null
            url to item
        }
        .groupBy({ it.first }, { it.second })
        .entries
        .sortedBy { it.key }
        .map { (url, subscriptionItems) ->
            val metadata = subscriptionItems.firstNotNullOfOrNull { it.metadata?.subscription }
            SubscriptionShareItem(
                url = url,
                name = metadata?.name?.takeIf { it.isNotBlank() }
                    ?: subscriptionItems.first().fullName,
                updateIntervalHours = metadata?.updateIntervalHours,
                lastRefreshAtEpochMs = metadata?.lastRefreshAtEpochMs,
                locationCount = subscriptionItems.size
            )
        }
}

private fun strings() =
    org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)

private fun chooseImageFile(owner: Frame): File? {
    val dialog = FileDialog(owner, strings().locationQr, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name ->
        name.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "bmp", "gif")
    }
    dialog.isVisible = true

    return dialog.files.firstOrNull()
}

private fun chooseConfigFile(owner: Frame): File? {
    val dialog = FileDialog(owner, "Import YPtun Config", FileDialog.LOAD)
    dialog.isVisible = true

    return dialog.files.firstOrNull()
}

private fun chooseSaveFile(owner: Frame, defaultName: String): File? {
    val dialog = FileDialog(owner, "Save YPtun Logs", FileDialog.SAVE)
    dialog.file = defaultName
    dialog.isVisible = true

    val fileName = dialog.file ?: return null
    val directory = dialog.directory ?: return File(fileName)

    return File(directory, fileName)
}

// ---------------------------------------------------------------------------------------
// Custom Steam-style system-tray menu (rendered in our own undecorated Compose window).

private val TRAY_MENU_WIDTH = 260.dp

/**
 * Height of the tray menu's WINDOW — deliberately larger than any menu it can hold.
 *
 * The old value was arithmetic over [TrayMenu]'s own paddings, and it kept being wrong: a location
 * name that wraps, a longer translation or a different display scale each made the content taller
 * than predicted, and an undecorated fixed-size window silently CLIPS what does not fit — which is
 * how «Выход» ended up cut off the bottom again. The window is transparent and the menu is pinned to
 * its bottom edge (the one anchored at the tray icon), so the surplus is invisible and nothing can
 * be clipped no matter how the content grows.
 */
private val TRAY_MENU_WINDOW_HEIGHT = 520.dp

@Composable
private fun TrayMenu(
    russian: Boolean,
    connected: Boolean,
    loading: Boolean,
    locationName: String?,
    canToggle: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onMyIp: () -> Unit,
    onFreeServers: () -> Unit,
    onHotkey: () -> Unit,
    onSettings: () -> Unit,
    onQuit: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(8.dp)
            .shadow(16.dp, RoundedCornerShape(18.dp), clip = false),
        shape = RoundedCornerShape(18.dp),
        color = scheme.surface,
        border = BorderStroke(1.dp, scheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(vertical = 6.dp)) {
            // Status header.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val dot = when {
                    connected -> Color(0xFF34C759)
                    loading -> scheme.primary
                    else -> scheme.outline
                }
                Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = when {
                            connected -> if (russian) "Подключено" else "Connected"
                            loading -> if (russian) "Подключение…" else "Connecting…"
                            else -> if (russian) "Отключено" else "Disconnected"
                        },
                        color = scheme.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!locationName.isNullOrBlank()) {
                        Text(
                            text = locationName,
                            color = scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            HorizontalDivider(color = scheme.outlineVariant, modifier = Modifier.padding(horizontal = 6.dp))
            TrayMenuItem(Icons.Outlined.Home, if (russian) "Открыть" else "Open", onClick = onOpen)
            TrayMenuItem(
                Icons.Outlined.PowerSettingsNew,
                when {
                    connected || loading -> if (russian) "Отключиться" else "Disconnect"
                    else -> if (russian) "Подключиться" else "Connect"
                },
                enabled = canToggle,
                tint = if (connected || loading) scheme.primary else scheme.onSurface,
                onClick = onToggle,
            )
            TrayMenuItem(Icons.Outlined.Public, if (russian) "Мой IP" else "My IP", onClick = onMyIp)
            TrayMenuItem(
                Icons.Outlined.Public,
                if (russian) "Бесплатные серверы" else "Free servers",
                onClick = onFreeServers,
            )
            TrayMenuItem(
                Icons.Outlined.Keyboard,
                if (russian) "Горячая клавиша" else "Global hotkey",
                onClick = onHotkey,
            )
            TrayMenuItem(Icons.Outlined.Settings, if (russian) "Настройки" else "Settings", onClick = onSettings)
            HorizontalDivider(color = scheme.outlineVariant, modifier = Modifier.padding(horizontal = 6.dp))
            TrayMenuItem(
                Icons.Outlined.Close,
                if (russian) "Выход" else "Quit",
                tint = scheme.error,
                onClick = onQuit,
            )
        }
    }
}

@Composable
private fun TrayMenuItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val rowTint = if (enabled) tint else scheme.onSurfaceVariant.copy(alpha = 0.4f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (hovered && enabled) scheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .hoverable(interaction, enabled = enabled)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = rowTint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, color = rowTint, fontSize = 13.sp)
    }
}

// ---------------------------------------------------------------------------------------
// Tray icon helpers: a status-colored dot badge composited onto the brand icon.

/**
 * Whether a StatusNotifierWatcher is registered on the session D-Bus - i.e. whether the desktop's
 * own panel/shell understands the modern SNI tray protocol that ComposeNativeTray speaks on Linux.
 * java.awt.SystemTray only speaks the legacy XEmbed protocol instead, which most Wayland-native
 * panels (Noctalia, most GTK4/QtQuick shells) don't implement at all - the icon silently never
 * appears. Probed via gdbus (ships with glib, near-universal), falling back to dbus-send; defaults
 * to false (AWT) if neither tool is present or the probe fails for any reason.
 */
private fun hasStatusNotifierWatcher(): Boolean {
    val probes = listOf(
        listOf(
            "gdbus", "call", "--session",
            "--dest", "org.freedesktop.DBus",
            "--object-path", "/org/freedesktop/DBus",
            "--method", "org.freedesktop.DBus.NameHasOwner",
            "org.kde.StatusNotifierWatcher",
        ),
        listOf(
            "dbus-send", "--session", "--dest=org.freedesktop.DBus",
            "--type=method_call", "--print-reply",
            "/org/freedesktop/DBus",
            "org.freedesktop.DBus.NameHasOwner",
            "string:org.kde.StatusNotifierWatcher",
        ),
    )
    for (probe in probes) {
        val output = runCatching {
            val process = ProcessBuilder(probe).redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            if (process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0) {
                text
            } else {
                null
            }
        }.getOrNull() ?: continue
        return output.contains("true")
    }
    return false
}

private fun loadTrayBaseImage(): java.awt.image.BufferedImage? = runCatching {
    javax.imageio.ImageIO.read(DesktopAppDependencies::class.java.getResource("/LinuxIcon.png"))
}.getOrNull()

private fun composeTrayImage(
    base: java.awt.image.BufferedImage?,
    badge: java.awt.Color,
): java.awt.Image? {
    if (base == null) return null
    val size = 32
    val out = java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(
        java.awt.RenderingHints.KEY_ANTIALIASING,
        java.awt.RenderingHints.VALUE_ANTIALIAS_ON,
    )
    g.setRenderingHint(
        java.awt.RenderingHints.KEY_INTERPOLATION,
        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
    )
    g.drawImage(base, 0, 0, size, size, null)
    // Status dot in the bottom-right with a dark ring so it reads on any wallpaper.
    val d = 13
    val x = size - d - 1
    val y = size - d - 1
    g.color = java.awt.Color(0, 0, 0, 180)
    g.fillOval(x - 1, y - 1, d + 2, d + 2)
    g.color = badge
    g.fillOval(x, y, d, d)
    g.dispose()
    return out
}

// ---------------------------------------------------------------------------------------
// Global hotkey: persistence (java.util.prefs), key mapping, and an in-app capture dialog.

private fun hotkeyPrefs() = java.util.prefs.Preferences.userRoot().node("org/olcbox/yptun")

private fun loadHotkeyBinding(): HotkeyBinding? {
    val p = hotkeyPrefs()
    val vk = p.getInt("hotkey_vk", 0)
    if (vk == 0) return null
    val mod = p.getInt("hotkey_mod", 0)
    val label = p.get("hotkey_label", "")
    return HotkeyBinding(mod, vk, label)
}

private fun saveHotkeyBinding(binding: HotkeyBinding?) {
    val p = hotkeyPrefs()
    if (binding == null) {
        p.remove("hotkey_vk"); p.remove("hotkey_mod"); p.remove("hotkey_label")
    } else {
        p.putInt("hotkey_vk", binding.vk)
        p.putInt("hotkey_mod", binding.modifiers)
        p.put("hotkey_label", binding.label)
    }
    runCatching { p.flush() }
}

/** Build a HotkeyBinding from a Compose key event, or null for modifier-only / no-modifier presses. */
private fun hotkeyFromKeyEvent(e: androidx.compose.ui.input.key.KeyEvent): HotkeyBinding? {
    val vk = e.key.nativeKeyCode
    // Ignore pure modifier keys (Ctrl/Alt/Shift/Win) pressed alone.
    val modKeys = setOf(
        java.awt.event.KeyEvent.VK_CONTROL, java.awt.event.KeyEvent.VK_ALT,
        java.awt.event.KeyEvent.VK_SHIFT, java.awt.event.KeyEvent.VK_META,
        java.awt.event.KeyEvent.VK_WINDOWS,
    )
    if (vk in modKeys || vk == 0) return null
    var mod = 0
    if (e.isCtrlPressed) mod = mod or HotkeyBinding.MOD_CONTROL
    if (e.isAltPressed) mod = mod or HotkeyBinding.MOD_ALT
    if (e.isShiftPressed) mod = mod or HotkeyBinding.MOD_SHIFT
    if (e.isMetaPressed) mod = mod or HotkeyBinding.MOD_WIN
    if (mod == 0) return null // require at least one modifier so it's a sane global hotkey
    val parts = buildList {
        if (e.isCtrlPressed) add("Ctrl")
        if (e.isAltPressed) add("Alt")
        if (e.isShiftPressed) add("Shift")
        if (e.isMetaPressed) add("Win")
        add(java.awt.event.KeyEvent.getKeyText(vk))
    }
    return HotkeyBinding(mod, vk, parts.joinToString("+"))
}

/**
 * True when picking [mode] must go through UAC first: only TUN needs administrator rights, and only
 * when this process does not already have them (the installed build normally elevates at launch).
 */
private fun needsElevationFor(mode: org.olcbox.app.vpn.AndroidConnectionMode): Boolean =
    mode == org.olcbox.app.vpn.AndroidConnectionMode.Tun && DesktopElevation.needsAdministratorForTun()

/**
 * Plain two-button confirmation window, in the app's own theme — used for "tunnel mode needs
 * administrator rights" and "another VPN client is running". Closing the window counts as dismiss,
 * so a prompt can never be left hanging with nothing behind it.
 */
@Composable
private fun DesktopConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    useDynamicColor: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.DialogWindow(
        onCloseRequest = onDismiss,
        state = androidx.compose.ui.window.rememberDialogState(size = DpSize(430.dp, 250.dp)),
        title = title,
    ) {
        AppTheme(useDynamicColor = useDynamicColor) {
            PaintNativeWindowBackground(window, MaterialTheme.colorScheme.surface)
            Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        message,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDismiss) { Text(dismissLabel) }
                        Button(onClick = onConfirm) { Text(confirmLabel) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HotkeyCaptureDialog(
    russian: Boolean,
    current: HotkeyBinding?,
    useDynamicColor: Boolean,
    onSave: (HotkeyBinding?) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.DialogWindow(
        onCloseRequest = onDismiss,
        state = androidx.compose.ui.window.rememberDialogState(size = DpSize(400.dp, 230.dp)),
        title = if (russian) "Горячая клавиша" else "Global hotkey",
    ) {
        AppTheme(useDynamicColor = useDynamicColor) {
            PaintNativeWindowBackground(window, MaterialTheme.colorScheme.surface)
            var captured by remember { mutableStateOf(current) }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp)
                        .focusRequester(focus)
                        .focusable()
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown) {
                                hotkeyFromKeyEvent(e)?.let { captured = it; return@onPreviewKeyEvent true }
                            }
                            false
                        },
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        if (russian) "Нажмите комбинацию (например, Ctrl+Alt+V) — она переключает VPN из любого приложения."
                        else "Press a combination (e.g. Ctrl+Alt+V) — it toggles the VPN from anywhere.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            captured?.label ?: (if (russian) "Не задано" else "Not set"),
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(onClick = { captured = null }) {
                            Text(if (russian) "Очистить" else "Clear")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDismiss) {
                            Text(if (russian) "Отмена" else "Cancel")
                        }
                        Button(onClick = { onSave(captured) }) {
                            Text(if (russian) "Сохранить" else "Save")
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// 2ip IP viewer: provider choice (2ip.ru / 2ip.io) + a dialog that shows the current IP in any state.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MyIpDialog(
    russian: Boolean,
    connected: Boolean,
    useDynamicColor: Boolean,
    fetchIp: suspend () -> String?,
    onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.DialogWindow(
        onCloseRequest = onDismiss,
        state = androidx.compose.ui.window.rememberDialogState(size = DpSize(420.dp, 290.dp)),
        title = if (russian) "Мой IP" else "My IP",
    ) {
        AppTheme(useDynamicColor = useDynamicColor) {
            val scheme = MaterialTheme.colorScheme
            PaintNativeWindowBackground(window, scheme.surface)
            var ip by remember { mutableStateOf<String?>(null) }
            var loading by remember { mutableStateOf(true) }
            val scope = rememberCoroutineScope()

            fun refresh() {
                loading = true
                ip = null
                scope.launch {
                    ip = fetchIp()
                    loading = false
                }
            }
            LaunchedEffect(Unit) { refresh() }

            Surface(color = scheme.surface, modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // The IP.
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = scheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = when {
                                    loading -> if (russian) "Загрузка…" else "Loading…"
                                    ip != null -> ip!!
                                    else -> if (russian) "Не удалось получить" else "Failed"
                                },
                                color = scheme.onSurface,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (connected) {
                                    if (russian) "Через VPN" else "Through VPN"
                                } else {
                                    if (russian) "Без VPN (реальный IP)" else "No VPN (real IP)"
                                },
                                color = if (connected) Color(0xFF34C759) else scheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { refresh() }) {
                            Text(if (russian) "Обновить" else "Refresh")
                        }
                        Button(onClick = onDismiss) {
                            Text(if (russian) "Закрыть" else "Close")
                        }
                    }
                }
            }
        }
    }
}
