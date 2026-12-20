package org.olcbox.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import org.olcbox.app.data.model.AppBehaviorSettings
import org.olcbox.app.data.model.CustomGroup
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.RoutingRules
import org.olcbox.app.ui.features.home.HomeScreen
import org.olcbox.app.ui.features.home.HomeScreenViewModel
import org.olcbox.app.ui.features.locations.LocationSettingsScreen
import org.olcbox.app.ui.features.locations.LocationViewModel
import org.olcbox.app.ui.legacy.HomeScreen as LegacyHomeScreen
import org.olcbox.app.ui.legacy.LocationSettingsScreen as LegacyLocationSettingsScreen
import org.olcbox.app.ui.navigation.AppScreen

@Composable
fun OlcboxAppContent(
    homeViewModel: HomeScreenViewModel,
    locationViewModel: LocationViewModel,
    currentScreen: AppScreen,
    onNavigate: (AppScreen) -> Unit,
    onToggleClick: () -> Unit,
    onImportFileRequested: () -> Unit,
    onImportFromClipboardRequested: (onImported: () -> Unit, onError: (String) -> Unit) -> Unit,
    // The «Добавить» field: import this text and reload the list (null → import without a platform reload).
    onImportTextRequested: ((text: String, onImported: () -> Unit, onError: (String) -> Unit) -> Unit)? = null,
    onScanQrRequested: () -> Unit = {},
    onCopyConfigRequested: () -> Unit,
    onShareLocationRequested: (LocationConfig) -> Unit = {},
    onSaveLogsRequested: (onSaved: (String) -> Unit, onError: (String) -> Unit) -> Unit,
    showAppSettingsButton: Boolean,
    showSplitTunnelingButton: Boolean = false,
    canScanQr: Boolean = false,
    onAppSettingsClick: () -> Unit,
    onSplitTunnelingClick: () -> Unit = {},
    confirmBeforeDelete: Boolean = true,
    allowVpsAutoInstall: Boolean = false,
    pingParallelism: Int = AppBehaviorSettings.DEFAULT_PING_PARALLELISM,
    freeServersLimit: Int = AppBehaviorSettings.DEFAULT_FREE_SERVERS_LIMIT,
    updateAvailable: Boolean = false,
    onUpdateClick: () -> Unit = {},
    onUnlockExperimental: () -> Unit = {},
    collapsedGroups: Set<String> = emptySet(),
    pinnedGroups: List<String> = emptyList(),
    pingSortedGroups: Set<String> = emptySet(),
    pingSortDescendingGroups: Set<String> = emptySet(),
    pinnedCustomLocations: List<String> = emptyList(),
    customLocationsPingSorted: Boolean = false,
    customLocationsPingSortDescending: Boolean = false,
    twoColumns: Boolean = false,
    showAutoButton: Boolean = true,
    showGroupAutoPick: Boolean = true,
    onToggleGroupCollapsed: (String) -> Unit = {},
    onToggleGroupPinned: (String) -> Unit = {},
    onSubscriptionKeyChanged: (String, String) -> Unit = { _, _ -> },
    onToggleGroupPingSort: (String) -> Unit = {},
    onToggleCustomLocationPinned: (String) -> Unit = {},
    onToggleCustomLocationsPingSort: () -> Unit = {},
    customGroups: List<CustomGroup> = emptyList(),
    onCreateFolder: (name: String, memberKeys: List<String>) -> Unit = { _, _ -> },
    onRenameFolder: (id: String, name: String) -> Unit = { _, _ -> },
    onDeleteFolder: (id: String) -> Unit = {},
    onAddToFolder: (id: String, memberKeys: List<String>) -> Unit = { _, _ -> },
    onRemoveFromFolder: (memberKeys: List<String>) -> Unit = {},
    onToggleFolderPinned: (String) -> Unit = {},
    onToggleFolderCollapsed: (String) -> Unit = {},
    // Desktop wide-window layout (locations list in a left pane) + the desktop mode switch slot.
    wideLayout: Boolean = false,
    extraConnectContent: (@Composable () -> Unit)? = null,
    // Desktop only: shows an exit button in the home screen's top bar.
    onExitClick: (() -> Unit)? = null,
    // For the home screen's ⋮ «Вид списка» sheet; null keeps it hidden.
    appBehavior: AppBehaviorSettings? = null,
    onAppBehaviorChanged: (AppBehaviorSettings) -> Unit = {},
    onShareSubscriptionRequested: ((url: String) -> Unit)? = null,
    isTunnelMode: Boolean? = null,
    onSelectTunnelMode: ((Boolean) -> Unit)? = null,
    routingRules: RoutingRules? = null,
    onRoutingRulesChanged: ((RoutingRules) -> Unit)? = null
) {
    val homeScrollState = rememberLazyListState()

    // A crossfade only looks like a crossfade if BOTH halves are on screen at the same time and
    // something opaque is behind them. The old spec faded the outgoing screen out over 160 ms while
    // the incoming one did not even start for 30 ms, so for a moment neither was opaque — on desktop
    // that is a bare (white) window showing through, the "белое на секунду" when entering any menu.
    // Callers additionally paint the app background behind this (Compose Desktop windows have none).
    AnimatedContent(
        targetState = currentScreen,
        label = "app_screen_transition",
        transitionSpec = {
            ContentTransform(
                targetContentEnter = fadeIn(
                    animationSpec = tween(
                        durationMillis = 220,
                        easing = LinearOutSlowInEasing
                    )
                ),
                // Outlasts the incoming fade so the two overlap for the whole transition.
                initialContentExit = fadeOut(
                    animationSpec = tween(
                        durationMillis = 220,
                        easing = LinearOutSlowInEasing
                    )
                ),
                sizeTransform = SizeTransform(
                    clip = false,
                    sizeAnimationSpec = { _, _ ->
                        tween(
                            durationMillis = 420,
                            easing = FastOutSlowInEasing
                        )
                    }
                )
            )
        }
    ) { screen ->
        when (screen) {
            AppScreen.Home -> {
                if (appBehavior?.legacyUi == true) {
                    LegacyHomeScreen(
                        viewModel = homeViewModel,
                        locationViewModel = locationViewModel,
                        scrollState = homeScrollState,
                        onToggleClick = onToggleClick,
                        onImportFileRequested = onImportFileRequested,
                        onImportFromClipboardRequested = onImportFromClipboardRequested,
                        onScanQrRequested = onScanQrRequested,
                        onCopyConfigRequested = onCopyConfigRequested,
                        onSaveLogsRequested = onSaveLogsRequested,
                        showAppSettingsButton = showAppSettingsButton,
                        showSplitTunnelingButton = showSplitTunnelingButton,
                        canScanQr = canScanQr,
                        onAppSettingsClick = onAppSettingsClick,
                        onSplitTunnelingClick = onSplitTunnelingClick,
                        onOpenLocationSettings = { id ->
                            locationViewModel.startEditing(id)
                            onNavigate(AppScreen.LocationSettings(id))
                        },
                        onAddLocation = {
                            locationViewModel.startEditing(null)
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        confirmBeforeDelete = confirmBeforeDelete,
                        pingParallelism = pingParallelism,
                        freeServersLimit = freeServersLimit,
                        updateAvailable = updateAvailable,
                        onUpdateClick = onUpdateClick,
                        onUnlockExperimental = onUnlockExperimental,
                        collapsedGroups = collapsedGroups,
                        pinnedGroups = pinnedGroups,
                        pingSortedGroups = pingSortedGroups,
                        pingSortDescendingGroups = pingSortDescendingGroups,
                        pinnedCustomLocations = pinnedCustomLocations,
                        customLocationsPingSorted = customLocationsPingSorted,
                        customLocationsPingSortDescending = customLocationsPingSortDescending,
                        twoColumns = twoColumns,
                        showAutoButton = showAutoButton,
                        showGroupAutoPick = showGroupAutoPick,
                        onToggleGroupCollapsed = onToggleGroupCollapsed,
                        onToggleGroupPinned = onToggleGroupPinned,
                        onSubscriptionKeyChanged = onSubscriptionKeyChanged,
                        onToggleGroupPingSort = onToggleGroupPingSort,
                        onToggleCustomLocationPinned = onToggleCustomLocationPinned,
                        onToggleCustomLocationsPingSort = onToggleCustomLocationsPingSort,
                        customGroups = customGroups,
                        onCreateFolder = onCreateFolder,
                        onRenameFolder = onRenameFolder,
                        onDeleteFolder = onDeleteFolder,
                        onAddToFolder = onAddToFolder,
                        onRemoveFromFolder = onRemoveFromFolder,
                        onToggleFolderPinned = onToggleFolderPinned,
                        onToggleFolderCollapsed = onToggleFolderCollapsed,
                        wideLayout = wideLayout,
                        extraConnectContent = extraConnectContent,
                        onExitClick = onExitClick
                    )
                    } else {
                    HomeScreen(
                        viewModel = homeViewModel,
                        locationViewModel = locationViewModel,
                        scrollState = homeScrollState,
                        onToggleClick = onToggleClick,
                        onImportFileRequested = onImportFileRequested,
                        onImportFromClipboardRequested = onImportFromClipboardRequested,
                        onScanQrRequested = onScanQrRequested,
                        onCopyConfigRequested = onCopyConfigRequested,
                        onSaveLogsRequested = onSaveLogsRequested,
                        showAppSettingsButton = showAppSettingsButton,
                        showSplitTunnelingButton = showSplitTunnelingButton,
                        canScanQr = canScanQr,
                        onAppSettingsClick = onAppSettingsClick,
                        onSplitTunnelingClick = onSplitTunnelingClick,
                        onOpenLocationSettings = { id ->
                            locationViewModel.startEditing(id)
                            onNavigate(AppScreen.LocationSettings(id))
                        },
                        onAddLocation = {
                            locationViewModel.startEditing(null)
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddLocationOfType = { engine, wireguard ->
                            locationViewModel.startEditing(null)
                            if (wireguard) locationViewModel.onWireguardEngineSelected()
                            else locationViewModel.onEngineChanged(engine)
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddVlessLocation = {
                            locationViewModel.startEditing(null)
                            locationViewModel.onVlessEngineSelected()
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddHysteria2Location = {
                            locationViewModel.startEditing(null)
                            locationViewModel.onHysteria2EngineSelected()
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddSstpLocation = {
                            locationViewModel.startEditing(null)
                            locationViewModel.onSstpEngineSelected()
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddNaiveLocation = {
                            locationViewModel.startEditing(null)
                            locationViewModel.onNaiveEngineSelected()
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onAddTurnableLocation = {
                            locationViewModel.startEditing(null)
                            locationViewModel.onEngineChanged(org.olcbox.app.data.model.EngineType.VkTurn)
                            locationViewModel.updateVkTurnDraft {
                                it.copy(
                                    core = org.olcbox.app.data.model.VkTurnConfig.CORE_TURNABLE,
                                    outbound = org.olcbox.app.data.model.VkTurnConfig.OUTBOUND_WIREGUARD,
                                )
                            }
                            onNavigate(AppScreen.LocationSettings(null))
                        },
                        onImportTextRequested = onImportTextRequested
                            ?: { text: String, onImported: () -> Unit, onError: (String) -> Unit ->
                                homeViewModel.onImportFullConfig(text, onImported, onError)
                            },
                        confirmBeforeDelete = confirmBeforeDelete,
                        pingParallelism = pingParallelism,
                        freeServersLimit = freeServersLimit,
                        updateAvailable = updateAvailable,
                        onUpdateClick = onUpdateClick,
                        onUnlockExperimental = onUnlockExperimental,
                        collapsedGroups = collapsedGroups,
                        pinnedGroups = pinnedGroups,
                        pingSortedGroups = pingSortedGroups,
                        pingSortDescendingGroups = pingSortDescendingGroups,
                        pinnedCustomLocations = pinnedCustomLocations,
                        customLocationsPingSorted = customLocationsPingSorted,
                        customLocationsPingSortDescending = customLocationsPingSortDescending,
                        twoColumns = twoColumns,
                        showAutoButton = showAutoButton,
                        showGroupAutoPick = showGroupAutoPick,
                        onToggleGroupCollapsed = onToggleGroupCollapsed,
                        onToggleGroupPinned = onToggleGroupPinned,
                        onSubscriptionKeyChanged = onSubscriptionKeyChanged,
                        onToggleGroupPingSort = onToggleGroupPingSort,
                        onToggleCustomLocationPinned = onToggleCustomLocationPinned,
                        onToggleCustomLocationsPingSort = onToggleCustomLocationsPingSort,
                        customGroups = customGroups,
                        onCreateFolder = onCreateFolder,
                        onRenameFolder = onRenameFolder,
                        onDeleteFolder = onDeleteFolder,
                        onAddToFolder = onAddToFolder,
                        onRemoveFromFolder = onRemoveFromFolder,
                        onToggleFolderPinned = onToggleFolderPinned,
                        onToggleFolderCollapsed = onToggleFolderCollapsed,
                        wideLayout = wideLayout,
                        extraConnectContent = extraConnectContent,
                        onExitClick = onExitClick,
                        appBehavior = appBehavior,
                        onAppBehaviorChanged = onAppBehaviorChanged,
                        onShareSubscriptionRequested = onShareSubscriptionRequested,
                        isTunnelMode = isTunnelMode,
                        onSelectTunnelMode = onSelectTunnelMode,
                        routingRules = routingRules,
                        onRoutingRulesChanged = onRoutingRulesChanged
                    )
                    }
            }

            is AppScreen.LocationSettings -> {
                if (appBehavior?.legacyUi == true) {
                    LegacyLocationSettingsScreen(
                        viewModel = locationViewModel,
                        homeViewModel = homeViewModel,
                        allowVpsAutoInstall = appBehavior.allowVpsAutoInstall,
                        confirmBeforeDelete = confirmBeforeDelete,
                        onShareLocationRequested = onShareLocationRequested,
                        onBack = {
                            homeViewModel.loadCurrentConfig()
                            onNavigate(AppScreen.Home)
                        }
                    )
                    } else {
                    LocationSettingsScreen(
                        viewModel = locationViewModel,
                        homeViewModel = homeViewModel,
                        allowVpsAutoInstall = allowVpsAutoInstall,
                        confirmBeforeDelete = confirmBeforeDelete,
                        onShareLocationRequested = onShareLocationRequested,
                        onBack = {
                            homeViewModel.loadCurrentConfig()
                            onNavigate(AppScreen.Home)
                        }
                    )
                    }
            }
        }
    }
}
