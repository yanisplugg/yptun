package org.olcbox.app.ui.features.locations

import org.olcbox.app.ui.i18n.LocalStrings
import org.olcbox.app.ui.components.SettingsCaption
import org.olcbox.app.ui.components.SettingsCard
import org.olcbox.app.ui.components.SettingsCardDivider
import org.olcbox.app.ui.components.SettingsCardRow
import org.olcbox.app.ui.components.SettingsCardToggle
import org.olcbox.app.ui.components.SettingsNote
import org.olcbox.app.ui.components.LocalSettingsGapColor
import org.olcbox.app.ui.components.MasterDnsResolversEditor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import org.olcbox.app.ui.i18n.LocalizationState
import org.olcbox.app.ui.i18n.stringsFor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import org.olcbox.app.ui.features.locations.components.SshAuthFields
import org.olcbox.app.ui.features.locations.components.SshKeyLoadButton
import org.olcbox.app.vpn.csqtt.CsqttInstallOptions
import org.olcbox.app.vpn.csqtt.rememberCsqttServerInstaller
import org.olcbox.app.vpn.wdtt.WdttInstallOptions
import org.olcbox.app.vpn.wdtt.rememberWdttServerInstaller
import org.olcbox.app.vpn.freeturn.FreeturnExit
import org.olcbox.app.vpn.freeturn.FreeturnInstallOptions
import org.olcbox.app.vpn.freeturn.rememberFreeturnServerInstaller
import org.olcbox.app.vpn.masterdns.MasterDnsInstallOptions
import org.olcbox.app.vpn.masterdns.rememberMasterDnsServerInstaller
import org.olcbox.app.vpn.snolc.SnolcInstallOptions
import org.olcbox.app.vpn.snolc.rememberSnolcServerInstaller
import org.olcbox.app.vpn.turnable.TurnableInstallOptions
import org.olcbox.app.vpn.turnable.rememberTurnableServerInstaller
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.olcbox.app.data.importer.VkTurnDraft
import org.olcbox.app.data.model.AdvancedCoreConfig
import org.olcbox.app.data.model.MasterDnsConfig
import org.olcbox.app.data.model.OpenFluxCarrier
import org.olcbox.app.data.model.OpenFluxConfig
import org.olcbox.app.data.model.SnolcConfig
import org.olcbox.app.data.model.ZapretConfig
import org.olcbox.app.vpn.zapret.ZapretAltProbeResult
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.ExtraRoom
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.importer.AwgIniEditor
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.ui.features.locations.components.LocalAllowConfigEditing
import org.olcbox.app.ui.features.locations.components.LockedLocationNotice
import org.olcbox.app.data.model.WarpMode
import org.olcbox.app.data.model.WarpProtocol
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.data.model.CsqttOptions
import org.olcbox.app.data.model.WdttPlusOptions
import org.olcbox.app.ui.components.PingButton
import org.olcbox.app.ui.features.home.HomeScreenViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationSettingsTopBar(
    shareEnabled: Boolean,
    onBack: () -> Unit,
    onShare: () -> Unit
) {
    TopAppBar(
        title = { Text(LocalStrings.current.locationSettingsTitle) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back"
                )
            }
        },
        actions = {
            IconButton(
                onClick = onShare,
                enabled = shareEnabled,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(48.dp),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = Icons.Outlined.Share,
                    contentDescription = "Share location"
                )
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationSettingsScreen(
    viewModel: LocationViewModel,
    homeViewModel: HomeScreenViewModel,
    allowVpsAutoInstall: Boolean = false,
    // "Подтверждение удаления" from app settings. The home screen already honours it for
    // subscriptions and bulk deletes; the per-config delete button below is the one place that used
    // to wipe a location on the first tap regardless of the setting.
    confirmBeforeDelete: Boolean = true,
    onShareLocationRequested: (LocationConfig) -> Unit = {},
    onBack: () -> Unit
) {
    val s = LocalStrings.current
    val config = viewModel.editingConfig
    // Settings → «Разрешить редактирование конфигураций»: every AmneziaWG parameter becomes a field.
    val allowConfigEditing = LocalAllowConfigEditing.current
    val name = viewModel.editingName
    if (viewModel.editingLocked) {
        val id = viewModel.editingId
        LockedLocationNotice(
            name = name,
            onBack = onBack,
            vkLink = if (config.engine == EngineType.VkTurn) config.vkturn?.vkLink.orEmpty() else null,
            onSaveVkLink = { link -> id?.let { viewModel.setLocationVkLink(it, link) } },
            vkturn = if (config.engine == EngineType.VkTurn) config.vkturn else null,
            onSaveVkSettings = { link, override ->
                id?.let { viewModel.setLocationVkSettings(it, link, override) }
            },
        )
        return
    }
    val isSaving = viewModel.isSaving
    val normalizedTransport = LocationConfig.normalizeTransport(
        config.transport,
        config.bypassProvider
    )
    // No WindowInsets.ime here (issue #40): the activity runs adjustPan like the rest of the app, and in
    // that mode Compose's IME insets are not reliable — after a long-press "Вставить" toolbar the value
    // stuck at the keyboard height once the keyboard was gone, so imePadding() left the bottom half of
    // the screen black and the Save bar hidden. adjustPan already moves the focused field above the
    // keyboard, so the screen needs no IME handling of its own.
    var showWdttInstall by remember { mutableStateOf(false) }
    if (showWdttInstall) {
        WdttInstallDialog(
            draft = viewModel.editingVkTurn,
            onApplyDraft = { update -> viewModel.updateVkTurnDraft(update) },
            onDismiss = { showWdttInstall = false }
        )
    }

    var showCsqttInstall by remember { mutableStateOf(false) }
    if (showCsqttInstall) {
        CsqttInstallDialog(
            draft = viewModel.editingVkTurn,
            onApplyDraft = { update -> viewModel.updateVkTurnDraft(update) },
            onDismiss = { showCsqttInstall = false }
        )
    }

    var showFreeturnInstall by remember { mutableStateOf(false) }
    if (showFreeturnInstall) {
        FreeturnInstallDialog(
            draft = viewModel.editingVkTurn,
            onApplyDraft = { update -> viewModel.updateVkTurnDraft(update) },
            onDismiss = { showFreeturnInstall = false }
        )
    }

    var showTurnableInstall by remember { mutableStateOf(false) }
    if (showTurnableInstall) {
        TurnableInstallDialog(
            draft = viewModel.editingVkTurn,
            onApplyDraft = { update -> viewModel.updateVkTurnDraft(update) },
            onDismiss = { showTurnableInstall = false }
        )
    }

    var showOlcRtcInstall by remember { mutableStateOf(false) }
    if (showOlcRtcInstall) {
        OlcRtcInstallDialog(
            config = viewModel.editingConfig,
            onApply = viewModel::applyOlcRtcServerInstall,
            onDismiss = { showOlcRtcInstall = false }
        )
    }

    var confirmDelete by remember { mutableStateOf(false) }
    fun deleteNow() {
        viewModel.editingId?.let { id -> viewModel.deleteLocation(id) { onBack() } } ?: onBack()
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(s.deleteLocationTitle) },
            text = { Text(s.deleteLocationMessage) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; deleteNow() }) {
                    Text(s.delete, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(s.cancel) }
            }
        )
    }

    var showEnginePicker by remember { mutableStateOf(false) }
    if (showEnginePicker) {
        EnginePickerSheet(
            selected = config.engine,
            wireguard = viewModel.isWireguardEngine,
            vless = viewModel.isVlessEngine,
            hysteria2 = viewModel.isHysteria2Engine,
            sstp = viewModel.isSstpEngine,
            naive = viewModel.isNaiveEngine,
            canSelectZapret = viewModel.canSelectZapretForCurrentEdit(),
            onDismiss = { showEnginePicker = false },
            onSelected = { engine ->
                showEnginePicker = false
                viewModel.onEngineChanged(engine)
            },
            onWireguard = {
                showEnginePicker = false
                viewModel.onWireguardEngineSelected()
            },
            onVless = {
                showEnginePicker = false
                viewModel.onVlessEngineSelected()
            },
            onHysteria2 = {
                showEnginePicker = false
                viewModel.onHysteria2EngineSelected()
            },
            onSstp = {
                showEnginePicker = false
                viewModel.onSstpEngineSelected()
            },
            onNaive = {
                showEnginePicker = false
                viewModel.onNaiveEngineSelected()
            }
        )
    }

    var showSnolcInstall by remember { mutableStateOf(false) }
    if (showSnolcInstall) {
        SnolcInstallDialog(
            config = viewModel.editingSnolc,
            onApplyConfig = { update -> viewModel.updateSnolc(update) },
            onDismiss = { showSnolcInstall = false }
        )
    }
    var showOpenFluxInstall by remember { mutableStateOf(false) }
    if (showOpenFluxInstall) {
        OpenFluxInstallDialog(
            config = viewModel.editingOpenFlux,
            onApplyConfig = { update -> viewModel.updateOpenFlux(update) },
            onDismiss = { showOpenFluxInstall = false }
        )
    }
    var showMasterDnsInstall by remember { mutableStateOf(false) }
    if (showMasterDnsInstall) {
        MasterDnsInstallDialog(
            config = viewModel.editingMasterDns,
            onApplyConfig = { update -> viewModel.updateMasterDns(update) },
            onDismiss = { showMasterDnsInstall = false }
        )
    }

    // The engines that run against your own server get one «install on VPS» action, offered first: most
    // people asking how to set one up have a VPS and nothing else. Which installer depends on the engine
    // (and, for VK-TURN, on its transport core).
    val autoInstall: (() -> Unit)? = when {
        !allowVpsAutoInstall -> null
        config.engine == EngineType.VkTurn -> when (viewModel.editingVkTurn.core) {
            VkTurnConfig.CORE_WDTT -> { { showWdttInstall = true } }
            VkTurnConfig.CORE_CSQTT -> { { showCsqttInstall = true } }
            VkTurnConfig.CORE_TURNABLE -> { { showTurnableInstall = true } }
            else -> { { showFreeturnInstall = true } }
        }
        config.engine == EngineType.MasterDns -> { { showMasterDnsInstall = true } }
        config.engine == EngineType.Snolc -> { { showSnolcInstall = true } }
        config.engine == EngineType.OpenFlux -> viewModel.editingOpenFlux
            .takeIf { !it.usesCarrier(OpenFluxConfig.TRANSPORT_AVITO) }
            ?.let { { showOpenFluxInstall = true } }
        config.engine == EngineType.Stealth || config.engine == EngineType.Chain -> { { showOlcRtcInstall = true } }
        else -> null
    }

    Scaffold(
        topBar = {
            LocationSettingsTopBar(
                shareEnabled = viewModel.isFormValid && !isSaving,
                onBack = onBack,
                onShare = { onShareLocationRequested(viewModel.editingConfig) }
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ActionsBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    showDelete = false,
                    isSaving = isSaving,
                    isFormValid = viewModel.isFormValid,
                    onDelete = { if (confirmBeforeDelete) confirmDelete = true else deleteNow() },
                    onSave = {
                        viewModel.saveEditing {
                            homeViewModel.loadCurrentConfig()
                            homeViewModel.restartVpnIfRunning()
                            onBack()
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        // A full screen, not a sheet: the gaps between card rows show the page background.
        CompositionLocalProvider(LocalSettingsGapColor provides MaterialTheme.colorScheme.background) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                SettingsTextField(
                    value = name,
                    onValueChange = viewModel::onNameChanged,
                    label = s.fieldName,
                    placeholder = s.locationNamePlaceholder,
                    enabled = !isSaving,
                    isError = viewModel.nameError != null,
                    supportingText = viewModel.nameError,
                    leadingIcon = Icons.Rounded.Public,
                    onClear = { viewModel.onNameChanged("") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                )
            }

            // An existing location: check it right under its name.
            if (viewModel.editingId != null) {
                item {
                    PingButton(
                        homeViewModel = homeViewModel,
                        configGetter = { viewModel.editingConfig }
                    )
                }
            }

            if (autoInstall != null) {
                item { AutoInstallCard(enabled = !isSaving, onInstall = autoInstall) }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsCaption(s.howToConnectSection)
                    SettingsCard {
                        SettingsCardRow(
                            title = s.engineTypeTitle,
                            value = engineDisplayName(
                                config.engine,
                                viewModel.isWireguardEngine,
                                viewModel.isVlessEngine,
                                viewModel.isHysteria2Engine,
                                viewModel.isSstpEngine,
                                viewModel.isNaiveEngine
                            ),
                            enabled = !isSaving,
                            onClick = { showEnginePicker = true }
                        )
                        // Routing profile applies wherever a rule-capable core runs (sing-box / Xray): every
                        // engine except pure Stealth (olcRTC has no routing layer).
                        if (config.engine != EngineType.Stealth) {
                            SettingsCardDivider()
                            RoutingProfileRow(
                                selected = config.routingProfileId,
                                profiles = homeViewModel.routingProfileChoices(),
                                enabled = !isSaving,
                                onSelected = viewModel::onRoutingProfileChanged
                            )
                        }
                        // AmneziaWG/WG always runs on sing-box through awgproxy: no core to choose.
                        if ((config.engine == EngineType.Standard || config.engine == EngineType.Chain) &&
                            !viewModel.isWireguardEngine &&
                            listOfNotNull(config.proxy, config.proxy2).none { it.type == ProxyProfile.TYPE_OPENVPN }
                        ) {
                            SettingsCardDivider()
                            CoreRow(
                                selected = config.core,
                                enabled = !isSaving,
                                // xhttp / FakeDNS configs can only run on xray-core — lock out sing-box.
                                singBoxLocked = config.requiresXray(),
                                onSelected = viewModel::onCoreChanged
                            )
                        }
                    }
                }
            }

            if (viewModel.isWireguardEngine) {
                item {
                    WireguardEngineSection(
                        ini = config.proxy?.awgConfig.orEmpty(),
                        missing = viewModel.wireguardMissing,
                        allowEditing = allowConfigEditing,
                        enabled = !isSaving,
                        onProtocol = viewModel::onWireguardProtocolChanged,
                        onIni = viewModel::onWireguardIniChanged,
                        onKnob = viewModel::onAwgKnobChanged
                    )
                }
            } else if (allowConfigEditing && config.proxy?.type == ProxyProfile.TYPE_AMNEZIAWG &&
                config.engine == EngineType.Chain
            ) {
                item {
                    AwgTuningSection(
                        ini = config.proxy?.awgConfig.orEmpty(),
                        enabled = !isSaving,
                        onChange = viewModel::onAwgKnobChanged
                    )
                }
            }

            if (config.engine == EngineType.Standard || config.engine == EngineType.Chain) {
                // Main proxy (основной аутбаунд) is the always-on primary outbound, but its editor field
                // is hidden by request — it comes from the imported/subscription config (config.proxy)
                // and is applied as-is. Only the core options + the optional second (cascade) proxy show.
                if (!viewModel.isWireguardEngine && (viewModel.editingId == null || allowConfigEditing)) {
                    when {
                        viewModel.isHysteria2Engine || config.proxy?.type == ProxyProfile.TYPE_HYSTERIA2 -> {
                            item {
                                ProxyField(
                                    title = "Hysteria 2",
                                    subtitle = "Ссылка hysteria2:// или параметры ниже",
                                    link = viewModel.editingProxyLink,
                                    currentProxy = config.proxy,
                                    error = viewModel.proxyError,
                                    enabled = !isSaving,
                                    onChange = viewModel::onProxyLinkChanged
                                )
                            }
                        }
                        viewModel.isSstpEngine || config.proxy?.type == ProxyProfile.TYPE_SSTP -> {
                            item {
                                ProxyField(
                                    title = "SSTP",
                                    subtitle = "Ссылка sstp:// или параметры ниже",
                                    link = viewModel.editingProxyLink,
                                    currentProxy = config.proxy,
                                    error = viewModel.proxyError,
                                    enabled = !isSaving,
                                    onChange = viewModel::onProxyLinkChanged
                                )
                            }
                        }
                        viewModel.isNaiveEngine || config.proxy?.type == ProxyProfile.TYPE_NAIVE -> {
                            item {
                                ProxyField(
                                    title = "NaïveProxy",
                                    subtitle = "Ссылка naive+https:// или параметры ниже",
                                    link = viewModel.editingProxyLink,
                                    currentProxy = config.proxy,
                                    error = viewModel.proxyError,
                                    enabled = !isSaving,
                                    onChange = viewModel::onProxyLinkChanged
                                )
                            }
                        }
                        viewModel.isVlessEngine || config.proxy?.type == ProxyProfile.TYPE_VLESS -> {
                            item {
                                ProxyField(
                                    title = "VLESS",
                                    subtitle = "Ссылка vless:// или конфиг",
                                    link = viewModel.editingProxyLink,
                                    currentProxy = config.proxy,
                                    error = viewModel.proxyError,
                                    enabled = !isSaving,
                                    onChange = viewModel::onProxyLinkChanged
                                )
                            }
                        }
                    }
                }
                if (allowConfigEditing && !viewModel.isWireguardEngine) {
                    when {
                        viewModel.isHysteria2Engine || config.proxy.isManuallyEditableHysteria2() -> {
                            item { Hysteria2Editor(config.proxy, enabled = !isSaving, onEdit = viewModel::editHysteria2) }
                        }
                        viewModel.isSstpEngine || config.proxy.isManuallyEditableSstp() -> {
                            item { SstpEditor(config.proxy, enabled = !isSaving, onEdit = viewModel::editSstp) }
                        }
                        viewModel.isNaiveEngine || config.proxy.isManuallyEditableNaive() -> {
                            item { NaiveEditor(config.proxy, enabled = !isSaving, onEdit = viewModel::editNaive) }
                        }
                        config.proxy.isManuallyEditableVless() -> {
                            item { VlessEditor(config.proxy, enabled = !isSaving, onEdit = viewModel::editVless) }
                        }
                    }
                }
                // Advanced core options appear only when a specific core (not Auto) is chosen.
                if (!viewModel.isWireguardEngine && config.core != ProxyCore.Auto) {
                    item {
                        AdvancedCoreSection(
                            core = config.core,
                            advanced = config.advanced ?: AdvancedCoreConfig(),
                            enabled = !isSaving,
                            onChange = viewModel::updateAdvanced
                        )
                    }
                }
                // Optional SECOND (cascade) proxy chained ON TOP of the main (traffic → main → second), and
                // Cloudflare WARP on either side — both make the exit harder to see, so one card.
                item {
                    var additionalOn by remember(config.proxy2 != null) {
                        mutableStateOf(config.proxy2 != null)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SettingsCaption(s.extraProtectionSection)
                        SettingsCard {
                            SettingsCardToggle(
                                title = s.enableAdditionalProxy,
                                subtitle = s.additionalProxySubtitle,
                                checked = additionalOn,
                                enabled = !isSaving,
                                onCheckedChange = { on ->
                                    additionalOn = on
                                    if (!on) viewModel.onProxy2LinkChanged("")
                                }
                            )
                            if (additionalOn) {
                                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                    ProxyField(
                                        title = s.additionalProxySection,
                                        subtitle = s.additionalProxySubtitle,
                                        link = viewModel.editingProxy2Link,
                                        currentProxy = config.proxy2,
                                        error = viewModel.proxy2Error,
                                        enabled = !isSaving,
                                        onChange = viewModel::onProxy2LinkChanged
                                    )
                                }
                            }
                            SettingsCardDivider()
                            SettingsCardToggle(
                                title = s.enableWarp,
                                subtitle = s.warpSubtitle,
                                checked = config.warpEnabled,
                                enabled = !isSaving,
                                onCheckedChange = viewModel::onWarpEnabledChanged
                            )
                            if (config.warpEnabled) {
                                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                                    val modes = listOf(WarpMode.Client, WarpMode.Server)
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = LocalStrings.current.warpModeSection,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                            modes.forEachIndexed { index, mode ->
                                                SegmentedButton(
                                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                                                    selected = config.warpMode == mode,
                                                    onClick = { viewModel.onWarpModeChanged(mode) },
                                                    enabled = !isSaving,
                                                    label = {
                                                        Text(
                                                            text = if (mode == WarpMode.Client) {
                                                                LocalStrings.current.warpModeClient
                                                            } else {
                                                                LocalStrings.current.warpModeServer
                                                            },
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                        Text(
                                            text = if (config.warpMode == WarpMode.Client) {
                                                LocalStrings.current.warpModeClientSubtitle
                                            } else {
                                                LocalStrings.current.warpModeServerSubtitle
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = LocalStrings.current.warpProtocolSection,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        val protocols = listOf(WarpProtocol.Wg, WarpProtocol.Awg)
                                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                            protocols.forEachIndexed { index, protocol ->
                                                SegmentedButton(
                                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = protocols.size),
                                                    selected = config.warpProtocol == protocol,
                                                    onClick = { viewModel.onWarpProtocolChanged(protocol) },
                                                    enabled = !isSaving,
                                                    label = {
                                                        Text(
                                                            text = if (protocol == WarpProtocol.Wg) {
                                                                LocalStrings.current.warpProtocolWg
                                                            } else {
                                                                LocalStrings.current.warpProtocolAwg
                                                            },
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                        Text(
                                            text = if (config.warpProtocol == WarpProtocol.Wg) {
                                                LocalStrings.current.warpProtocolWgSubtitle
                                            } else {
                                                LocalStrings.current.warpProtocolAwgSubtitle
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        OutlinedButton(
                                            onClick = { viewModel.onResetWarpConfig() },
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = !isSaving
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(LocalStrings.current.warpResetConfigButton)
                                        }
                                        if (viewModel.warpResetSuccess) {
                                            Text(
                                                text = LocalStrings.current.warpResetConfigSuccess,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(top = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (config.engine == EngineType.VkTurn) {
                vkTurnSection(
                    draft = viewModel.editingVkTurn,
                    enabled = !isSaving,
                    showAutoInstall = false,
                    onChange = viewModel::updateVkTurnDraft,
                    onWdttAutoInstall = { showWdttInstall = true },
                    onCsqttAutoInstall = { showCsqttInstall = true },
                    onTurnableAutoInstall = { showTurnableInstall = true },
                    onFreeturnAutoInstall = { showFreeturnInstall = true }
                )
            }

            if (config.engine == EngineType.MasterDns) {
                masterDnsSection(
                    config = viewModel.editingMasterDns,
                    enabled = !isSaving,
                    showAutoInstall = false,
                    onChange = viewModel::updateMasterDns,
                    onMasterDnsAutoInstall = { showMasterDnsInstall = true }
                )
            }

            if (config.engine == EngineType.Snolc) {
                snolcSection(
                    config = viewModel.editingSnolc,
                    enabled = !isSaving,
                    showAutoInstall = false,
                    onChange = viewModel::updateSnolc,
                    onAutoInstall = { showSnolcInstall = true }
                )
            }

            if (config.engine == EngineType.OpenFlux) {
                openFluxSection(
                    config = viewModel.editingOpenFlux,
                    enabled = !isSaving,
                    showAutoInstall = false,
                    onChange = viewModel::updateOpenFlux,
                    onAutoInstall = { showOpenFluxInstall = true }
                )
            }

            if (config.engine == EngineType.Zapret) {
                zapretSection(
                    config = viewModel.editingZapret,
                    enabled = !isSaving,
                    autoTuning = viewModel.zapretAutoTuning,
                    probeResults = viewModel.zapretProbeResults,
                    lastAutoPicked = viewModel.zapretLastAutoPicked,
                    onAutoTune = viewModel::runZapretAutoTune,
                    onChange = viewModel::updateZapret,
                )
            }

            if (config.engine == EngineType.Stealth || config.engine == EngineType.Chain) {
            item {
                ConnectionTypePicker(
                    selectedProvider = config.bypassProvider,
                    serviceProvider = viewModel.editingServiceProvider,
                    enabled = !isSaving,
                    onProviderSelected = viewModel::onBypassProviderChanged
                )
            }

            if (!isJitsiProvider(config.bypassProvider)) {
                item {
                    ProviderPicker(
                        selectedProvider = config.bypassProvider,
                        enabled = !isSaving,
                        onProviderSelected = viewModel::onBypassProviderChanged
                    )
                }
            }

            if (LocationConfig.supportedTransportsForProvider(config.bypassProvider).size > 1) {
                item {
                    TransportPicker(
                        selectedProvider = config.bypassProvider,
                        selectedTransport = config.transport,
                        enabled = !isSaving,
                        onTransportSelected = viewModel::onTransportChanged
                    )
                }
            }

            if (normalizedTransport == LocationConfig.TRANSPORT_VP8CHANNEL) {
                item {
                    Vp8OptionsCard(
                        fps = config.vp8Fps,
                        batch = config.vp8Batch,
                        enabled = !isSaving,
                        onFpsChanged = viewModel::onVp8FpsChanged,
                        onBatchChanged = viewModel::onVp8BatchChanged
                    )
                }
            }

            item {
                SettingsTextField(
                    value = config.id,
                    onValueChange = viewModel::onServerChanged,
                    label = roomIdLabel(config.bypassProvider),
                    placeholder = roomIdPlaceholder(config.bypassProvider),
                    enabled = !isSaving,
                    isError = viewModel.serverError != null,
                    supportingText = viewModel.serverError,
                    leadingIcon = Icons.Rounded.MeetingRoom,
                    onClear = { viewModel.onServerChanged("") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = roomKeyboardType(config.bypassProvider),
                        imeAction = ImeAction.Next
                    )
                )
            }

            item {
                SettingsTextField(
                    value = config.key,
                    onValueChange = viewModel::onPasswordChanged,
                    label = LocalStrings.current.encryptionKey,
                    placeholder = "64 hex characters",
                    enabled = !isSaving,
                    isError = viewModel.keyError != null,
                    supportingText = viewModel.keyError,
                    leadingIcon = Icons.Rounded.Key,
                    onClear = { viewModel.onPasswordChanged("") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                )
            }

            item {
                MultiRoomSection(
                    enabled = config.multiRoomEnabled,
                    rooms = config.extraRooms,
                    mainProvider = config.bypassProvider,
                    saving = isSaving,
                    isChain = config.engine == EngineType.Chain,
                    bondEnabled = config.multiRoomBond,
                    bondPort = config.bondPort.takeIf { it > 0 }?.toString() ?: "",
                    onToggle = viewModel::onMultiRoomToggle,
                    onAdd = viewModel::onExtraRoomAdd,
                    onChange = viewModel::onExtraRoomChanged,
                    onRemove = viewModel::onExtraRoomRemoved,
                    onBondToggle = viewModel::onMultiRoomBondToggle,
                    onBondPortChange = viewModel::onBondPortChanged
                )
            }

            }

            if (viewModel.editingId == null) {
                item {
                    PingButton(
                        homeViewModel = homeViewModel,
                        configGetter = { viewModel.editingConfig }
                    )
                }
            } else {
                item {
                    TextButton(
                        onClick = { if (confirmBeforeDelete) confirmDelete = true else deleteNow() },
                        enabled = !isSaving,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                    ) {
                        Text(s.deleteLocationButton)
                    }
                }
            }
        }
        }
    }
}

/** Multi-room (Stealth/Chain): toggle + up to [LocationConfig.MAX_EXTRA_ROOMS] extra rooms (provider/room/key). */
@Composable
private fun MultiRoomSection(
    enabled: Boolean,
    rooms: List<ExtraRoom>,
    mainProvider: String,
    saving: Boolean,
    isChain: Boolean,
    bondEnabled: Boolean,
    bondPort: String,
    onToggle: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onChange: (Int, (ExtraRoom) -> ExtraRoom) -> Unit,
    onRemove: (Int) -> Unit,
    onBondToggle: (Boolean) -> Unit,
    onBondPortChange: (String) -> Unit
) {
    val providers = listOf(
        LocationConfig.PROVIDER_MTS_LINK,
        LocationConfig.PROVIDER_DION,
        LocationConfig.PROVIDER_KTALK,
        LocationConfig.PROVIDER_VK_CALLS,
        LocationConfig.PROVIDER_JAZZ,
        LocationConfig.PROVIDER_TELEMOST,
        LocationConfig.PROVIDER_WB_STREAM,
        LocationConfig.PROVIDER_JITSI
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SectionTitle(
            title = "Мультикомната",
            subtitle = "До ${LocationConfig.MAX_EXTRA_ROOMS + 1} комнат одновременно — скорость складывается (балансировка по соединениям)"
        )
        VkTurnSwitchRow(
            label = "Включить мультикомнату",
            checked = enabled,
            enabled = !saving,
            onCheckedChange = onToggle
        )
        if (enabled) {
            // Stage-2 bond (Chain only): aggregate the SINGLE proxy flow across rooms instead of
            // round-robining connections. Needs the bond reassembler running on the olcRTC server.
            if (isChain) {
                VkTurnSwitchRow(
                    label = "Бондинг потока (Stage-2)",
                    checked = bondEnabled,
                    enabled = !saving,
                    onCheckedChange = onBondToggle
                )
                if (bondEnabled) {
                    VkTurnField(
                        value = bondPort,
                        onValueChange = { v -> onBondPortChange(v.filter(Char::isDigit)) },
                        label = "Порт bond-сервера",
                        placeholder = "${LocationConfig.DEFAULT_BOND_PORT} (по умолчанию) — на сервере olcRTC",
                        enabled = !saving,
                        keyboardType = KeyboardType.Number
                    )
                }
            }
            rooms.forEachIndexed { index, room ->
                val prov = room.provider.ifBlank { mainProvider }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Комната ${index + 2}",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { onRemove(index) }, enabled = !saving) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Удалить")
                        }
                    }
                    SettingsDropdown(
                        label = "Провайдер",
                        selectedValue = prov,
                        options = providers,
                        enabled = !saving,
                        onValueSelected = { v -> onChange(index) { it.copy(provider = v, transport = "") } },
                        valueLabel = { it }
                    )
                    // Per-room transport: each room may run a DIFFERENT transport than the main one (the
                    // data model + multiRoomSpecs already honour ExtraRoom.transport). Only offered when
                    // the provider actually supports more than one, mirroring the main transport row.
                    if (LocationConfig.supportedTransportsForProvider(prov).size > 1) {
                        TransportPicker(
                            selectedProvider = prov,
                            selectedTransport = room.transport,
                            enabled = !saving,
                            onTransportSelected = { v -> onChange(index) { it.copy(transport = v) } }
                        )
                    }
                    SettingsTextField(
                        value = room.room,
                        onValueChange = { v -> onChange(index) { it.copy(room = v) } },
                        label = roomIdLabel(prov),
                        placeholder = roomIdPlaceholder(prov),
                        enabled = !saving,
                        isError = false,
                        supportingText = null,
                        leadingIcon = Icons.Rounded.MeetingRoom,
                        onClear = { onChange(index) { it.copy(room = "") } },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = roomKeyboardType(prov),
                            imeAction = ImeAction.Next
                        )
                    )
                    SettingsTextField(
                        value = room.key,
                        onValueChange = { v -> onChange(index) { it.copy(key = v) } },
                        label = LocalStrings.current.encryptionKey,
                        placeholder = "64 hex",
                        enabled = !saving,
                        isError = false,
                        supportingText = null,
                        leadingIcon = Icons.Rounded.Key,
                        visualTransformation = PasswordVisualTransformation(),
                        onClear = { onChange(index) { it.copy(key = "") } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )
                }
            }
            if (rooms.size < LocationConfig.MAX_EXTRA_ROOMS) {
                Button(onClick = onAdd, enabled = !saving) {
                    Text("Добавить комнату")
                }
            }
        }
    }
}

/** A section's caption, the same small caps as on the settings pages, with an optional note under it. */
@Composable
private fun SectionTitle(
    title: String,
    subtitle: String? = null
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SettingsCaption(title)
        if (subtitle != null) SettingsNote(subtitle)
    }
}

private const val WIREGUARD_NEEDS_EDITING = "Загрузите файл конфигурации или включите в настройках «Разрешить редактирование конфигураций», чтобы ввести ключи и параметры вручную"
/**
 * The AmneziaWG/WG engine page: the protocol (AmneziaWG has obfuscation parameters, WireGuard none) and, with the
 * "allow editing configurations" setting, every parameter of the wg-quick config as its own field, keys included.
 */
@Composable
private fun WireguardEngineSection(
    ini: String,
    missing: List<String>,
    allowEditing: Boolean,
    enabled: Boolean,
    onProtocol: (Boolean) -> Unit,
    onIni: (String) -> Unit,
    onKnob: (AwgIniEditor.Knob, String) -> Unit
) {
    val s = LocalStrings.current
    val isAwg = AwgIniEditor.isAwg(ini)
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsCaption(s.wgProtocolTitle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = isAwg, onClick = { onProtocol(true) }, enabled = enabled, label = { Text("AmneziaWG") })
            FilterChip(selected = !isAwg, onClick = { onProtocol(false) }, enabled = enabled, label = { Text("WireGuard") })
        }
        if (!allowEditing) {
            val loaded = missing.isEmpty()
            if (loaded) {
                Text(
                    "✓ ${s.wgLoaded}: ${if (isAwg) "AmneziaWG" else "WireGuard"} · ${AwgIniEditor.get(ini, "Endpoint", AwgIniEditor.Section.Peer)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                // The parameters are fields, and fields are what "allow editing configurations" turns on.
                Text(WIREGUARD_NEEDS_EDITING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            SshKeyLoadButton(enabled = enabled, onKeyLoaded = onIni, label = if (loaded) s.wgReplaceFile else s.wgLoadFile)
        } else if (missing.isNotEmpty()) {
            Text(
                s.wgMissingPrefix + missing.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (allowEditing) {
            SettingsCaption(s.wgConnectionTitle)
            AwgIniEditor.CONNECTION.forEach { knob ->
                VkTurnField(
                    value = AwgIniEditor.get(ini, knob.key, knob.section),
                    onValueChange = { onKnob(knob, it) },
                    label = knob.key,
                    placeholder = knob.hint,
                    enabled = enabled
                )
            }
            if (isAwg) {
                AwgTuningSection(ini = ini, enabled = enabled, onChange = onKnob)
            } else {
                // Plain WireGuard has no obfuscation, only the tunnel itself.
                listOf("MTU", "PersistentKeepalive", "DNS")
                    .mapNotNull { key -> AwgIniEditor.KNOBS.firstOrNull { it.key == key } }
                    .forEach { knob ->
                        VkTurnField(
                            value = AwgIniEditor.get(ini, knob.key, knob.section),
                            onValueChange = { onKnob(knob, it) },
                            label = knob.key,
                            placeholder = knob.hint,
                            enabled = enabled,
                            keyboardType = if (knob.kind == AwgIniEditor.Kind.Number) KeyboardType.Number else KeyboardType.Text
                        )
                    }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyField(
    title: String,
    subtitle: String,
    link: String,
    currentProxy: ProxyProfile?,
    error: String?,
    enabled: Boolean,
    onChange: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionTitle(
            title = title,
            subtitle = subtitle
        )
        OutlinedTextField(
            value = link,
            onValueChange = onChange,
            label = { Text(LocalStrings.current.proxyLinkOrConfig) },
            placeholder = { Text("vless://… / mieru://… / { \"type\": … }") },
            enabled = enabled,
            isError = error != null,
            supportingText = {
                val text = error
                    ?: currentProxy?.let { "${it.protocolDisplayName()} · ${it.displayName()}" }
                if (text != null) Text(text)
            },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * MasterDNS (DNS tunnel) editor: the tunnel domain(s), the shared encryption key + cipher, and the DNS
 * resolvers that reach them. The client carries TCP inside ordinary DNS queries to the MasterDnsVPN
 * server and serves a local SOCKS5 the TUN bridge consumes directly. Several resolvers are the point
 * of the protocol — it spreads traffic across all of them, duplicates packets on lossy links and drops
 * resolvers that stop answering — so the field takes a list.
 */
private fun LazyListScope.masterDnsSection(
    config: MasterDnsConfig,
    enabled: Boolean,
    showAutoInstall: Boolean,
    onChange: ((MasterDnsConfig) -> MasterDnsConfig) -> Unit,
    onMasterDnsAutoInstall: () -> Unit
) {
    item {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "MasterDNS — туннель через DNS",
                subtitle = "Домен и ключ шифрования от вашего MasterDNS-сервера; резолверы можно подобрать автоматически через Smart Pool"
            )
            OutlinedTextField(
                value = config.domains,
                onValueChange = { v -> onChange { it.copy(domains = v) } },
                label = { Text("Домен(ы) туннеля") },
                placeholder = { Text("v.example.com, v2.example.com") },
                enabled = enabled,
                minLines = 1,
                modifier = Modifier.fillMaxWidth()
            )
            VkTurnField(
                value = config.encryptionKey,
                onValueChange = { v -> onChange { it.copy(encryptionKey = v.trim()) } },
                label = "Ключ шифрования",
                placeholder = "содержимое encrypt_key.txt с сервера",
                enabled = enabled
            )
            MasterDnsEncryptionSelector(
                selected = config.encryptionMethod,
                enabled = enabled,
                onSelected = { v -> onChange { it.copy(encryptionMethod = v) } }
            )
            MasterDnsResolversEditor(
                config = config,
                enabled = enabled,
                onChange = onChange
            )
            MasterDnsTuningRow(
                config = config,
                enabled = enabled,
                onChange = onChange
            )
            // Auto-install the MasterDNS-сервер on a VPS (direct mode: resolver→VPS:port). Hidden unless
            // the user enabled "Автоустановка на VPS" in app settings (off by default).
            if (showAutoInstall) {
                OutlinedButton(
                    onClick = onMasterDnsAutoInstall,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Автоустановка на VPS")
                }
            }
        }
    }

    // Optional proxy chained ON TOP of the MasterDNS tunnel: traffic → MasterDNS → proxy → internet (the
    // proxy server is dialled THROUGH the MasterDNS SOCKS), so the public exit is the proxy. Same idea as
    // "proxy over VK-TURN".
    proxyOverTunnelSection(
        tunnel = "MasterDNS",
        exitName = "MasterDNS-сервер",
        proxyLink = config.proxyLink,
        proxyCore = config.proxyCore,
        enabled = enabled,
        onLinkChange = { v -> onChange { it.copy(proxyLink = v) } },
        onCoreChange = { v -> onChange { it.copy(proxyCore = v) } },
    )
}

/**
 * "Proxy over <tunnel>": a VLESS/Trojan/SS server dialled THROUGH the tunnel's local SOCKS, so the public
 * exit is that proxy instead of the tunnel's own server. Shared by the MasterDNS and OpenFlux editors.
 */
private fun LazyListScope.proxyOverTunnelSection(
    tunnel: String,
    exitName: String,
    proxyLink: String,
    proxyCore: ProxyCore,
    enabled: Boolean,
    onLinkChange: (String) -> Unit,
    onCoreChange: (ProxyCore) -> Unit,
) {
    item {
        var proxyOn by remember(proxyLink.isNotBlank()) {
            mutableStateOf(proxyLink.isNotBlank())
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "Прокси поверх $tunnel",
                subtitle = "VLESS/Trojan/SS, который дозванивается ЧЕРЕЗ туннель $tunnel — выходной IP будет прокси, а не $exitName"
            )
            VkTurnSwitchRow(
                label = "Прокси поверх $tunnel",
                checked = proxyOn,
                enabled = enabled,
                onCheckedChange = { on ->
                    proxyOn = on
                    if (!on) onLinkChange("")
                }
            )
            if (proxyOn) {
                OutlinedTextField(
                    value = proxyLink,
                    onValueChange = onLinkChange,
                    label = { Text(LocalStrings.current.proxyLink) },
                    placeholder = { Text("vless://… / trojan://… / ss://…") },
                    enabled = enabled,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                CoreSelector(
                    selected = proxyCore,
                    enabled = enabled,
                    onSelected = onCoreChange
                )
            }
        }
    }
}

/**
 * Detailed VK-TURN (freeturn + WireGuard) editor. Every field feeds [VkTurnDraft]; the view model
 * rebuilds the freeturn:// link and the sing-box WireGuard outbound from it on each change.
 */
private fun LazyListScope.vkTurnSection(
    draft: VkTurnDraft,
    enabled: Boolean,
    showAutoInstall: Boolean,
    onChange: ((VkTurnDraft) -> VkTurnDraft) -> Unit,
    onWdttAutoInstall: () -> Unit,
    onCsqttAutoInstall: () -> Unit,
    onTurnableAutoInstall: () -> Unit,
    onFreeturnAutoInstall: () -> Unit
) {
    item {
        org.olcbox.app.ui.components.VkTurnAccountCard()
    }

    if (draft.core != VkTurnConfig.CORE_TURNABLE) item {
        val isWorkspace = draft.core != VkTurnConfig.CORE_WDTT &&
            draft.core != VkTurnConfig.CORE_CSQTT &&
            draft.provider.equals("workspace", ignoreCase = true)
        val isWdttTeams = draft.core == VkTurnConfig.CORE_WDTT &&
            draft.wdttPlus.authMode.trim().lowercase() in setOf("", "teams")
        val canAutoCall = draft.core in setOf("", VkTurnConfig.CORE_FREETURN, VkTurnConfig.CORE_WDTT) &&
            !isWorkspace &&
            (draft.core != VkTurnConfig.CORE_WDTT || draft.wdttPlus.authMode.trim().lowercase() in setOf("", "account"))
        VkTurnLinksField(
            value = draft.vkLink,
            enabled = enabled,
            placeholderOverride = if (isWorkspace) "https://calls.myteam.mail.ru/join/…" else null,
            subtitleOverride = when {
                canAutoCall && draft.vkAutoCreateCall -> "Если выполнен вход в VK, звонок создастся автоматически (поле можно оставить пустым)."
                isWdttTeams -> "Необязательно для VK Teams (оставьте пустым или укажите ссылку для резервного режима)."
                isWorkspace -> "Вставьте гостевую инвайт-ссылку VK WorkSpace (аккаунт VK не требуется)."
                else -> null
            },
            onChange = { v -> onChange { it.copy(vkLink = v) } },
        )
        if (canAutoCall) {
            Spacer(Modifier.height(8.dp))
            VkTurnSwitchRow(
                label = "Автосоздание звонка VK (при авторизации)",
                checked = draft.vkAutoCreateCall,
                enabled = enabled,
                onCheckedChange = { checked -> onChange { it.copy(vkAutoCreateCall = checked) } }
            )
        }
    }

    // VK-TURN transport core: freeturn (default) vs WDTT. WDTT aggregates a single WG flow across the
    // VK call-links via chunk-affinity dispatch; it dials its own wdtt-server and reuses the WG exit below.
    item {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "Транспортное ядро VK-TURN",
                subtitle = "freeturn — стандартный клиент; qWDTT — агрегация; csqtt — TURN/RTP; Turnable — модульный relay/mpath-клиент (Android)"
            )
            SettingsDropdown(
                label = "Ядро",
                selectedValue = draft.core.ifBlank { VkTurnConfig.CORE_FREETURN },
                options = listOf(
                    VkTurnConfig.CORE_FREETURN,
                    VkTurnConfig.CORE_WDTT,
                    VkTurnConfig.CORE_CSQTT,
                    VkTurnConfig.CORE_TURNABLE,
                ),
                enabled = enabled,
                onValueSelected = { v ->
                    onChange {
                        it.copy(
                            core = v,
                            outbound = if (v == VkTurnConfig.CORE_TURNABLE) VkTurnConfig.OUTBOUND_WIREGUARD else it.outbound,
                        )
                    }
                },
                valueLabel = {
                    when (it) {
                        VkTurnConfig.CORE_WDTT -> "qWDTT (агрегация по звонкам)"
                        VkTurnConfig.CORE_CSQTT -> "csqtt (TURN/RTP, Rust)"
                        VkTurnConfig.CORE_TURNABLE -> "Turnable (relay/mpath, Android)"
                        else -> "freeturn (стандарт)"
                    }
                }
            )
            if (draft.core == VkTurnConfig.CORE_CSQTT) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(
                        value = draft.csqttPeer,
                        onValueChange = { v -> onChange { it.copy(csqttPeer = v.trim()) } },
                        label = "IP сервера csqtt",
                        placeholder = "203.0.113.7",
                        enabled = enabled,
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier.weight(2f)
                    )
                    VkTurnField(
                        value = draft.csqttPort,
                        onValueChange = { v -> onChange { it.copy(csqttPort = v.filter(Char::isDigit)) } },
                        label = "Порт",
                        placeholder = "46000",
                        enabled = enabled,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f)
                    )
                }
                VkTurnField(
                    value = draft.csqttPassword,
                    onValueChange = { v -> onChange { it.copy(csqttPassword = v) } },
                    label = "Пароль csqtt",
                    placeholder = "ключ WRAP выводится из пароля",
                    enabled = enabled
                )
                // Auto-install the csqtt server on a VPS (opens an SSH connect dialog); same gate as qWDTT.
                if (showAutoInstall) {
                    OutlinedButton(
                        onClick = onCsqttAutoInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Автоустановка на VPS")
                    }
                }
                VkTurnField(
                    value = draft.csqttWorkers,
                    onValueChange = { v -> onChange { it.copy(csqttWorkers = v.filter(Char::isDigit)) } },
                    label = "Воркеры csqtt (0 — по умолчанию)",
                    placeholder = "0 — авто (27 на звонок, до 72); кратно 9, максимум 126",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number
                )
                CsqttAdvanced(
                    options = draft.csqtt,
                    enabled = enabled,
                    onChange = { transform -> onChange { it.copy(csqtt = transform(it.csqtt)) } }
                )
            }
            if (draft.core == VkTurnConfig.CORE_WDTT) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(
                        value = draft.wdttPeer,
                        onValueChange = { v -> onChange { it.copy(wdttPeer = v.trim()) } },
                        label = "IP сервера WDTT",
                        placeholder = "203.0.113.7",
                        enabled = enabled,
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier.weight(2f)
                    )
                    VkTurnField(
                        value = draft.wdttPort,
                        onValueChange = { v -> onChange { it.copy(wdttPort = v.filter(Char::isDigit)) } },
                        label = "Порт",
                        placeholder = "56000",
                        enabled = enabled,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f)
                    )
                }
                VkTurnField(
                    value = draft.wdttPassword,
                    onValueChange = { v -> onChange { it.copy(wdttPassword = v) } },
                    label = "Пароль WDTT",
                    placeholder = "ключ WRAP выводится из пароля",
                    enabled = enabled
                )
                // Auto-install the wdtt-server on a VPS (opens an SSH connect dialog). Hidden unless the
                // user enabled "Автоустановка на VPS" in app settings (off by default — SSH deploy is advanced).
                if (showAutoInstall) {
                    OutlinedButton(
                        onClick = onWdttAutoInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Автоустановка на VPS")
                    }
                }
                VkTurnField(
                    value = draft.wdttWorkers,
                    onValueChange = { v -> onChange { it.copy(wdttWorkers = v.filter(Char::isDigit)) } },
                    label = "Воркеры WDTT (0 — по умолчанию)",
                    placeholder = "0 — авто; кратно 9, максимум 108",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number
                )
                WdttPlusAdvanced(
                    options = draft.wdttPlus,
                    enabled = enabled,
                    onChange = { transform -> onChange { it.copy(wdttPlus = transform(it.wdttPlus)) } }
                )
            }
            if (draft.core == VkTurnConfig.CORE_TURNABLE) {
                OutlinedTextField(
                    value = draft.turnableConfig,
                    onValueChange = { value -> onChange { it.copy(turnableConfig = value) } },
                    label = { Text("Turnable client config") },
                    placeholder = { Text("turnable://… или JSON") },
                    enabled = enabled,
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Turnable запускается отдельным Android-процессом; WireGuard ниже подключается к его локальному UDP-порту.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (showAutoInstall) {
                    OutlinedButton(
                        onClick = onTurnableAutoInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Установить Turnable на VPS")
                    }
                }
            }
        }
    }

    // freeturn-only transport/exit section — entirely hidden for the WDTT core (it connects purely by the
    // wdtt-server IP[:port] above and fetches its WireGuard config from the server).
    if (draft.core != VkTurnConfig.CORE_WDTT && draft.core != VkTurnConfig.CORE_CSQTT &&
        draft.core != VkTurnConfig.CORE_TURNABLE) item {
        val isWdtt = false
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = LocalStrings.current.freeturnTransportSection,
                subtitle = LocalStrings.current.freeturnTransportSubtitle
            )
            // freeturn-specific peer/transport/obfuscation fields — hidden for the WDTT core, which uses
            // its own wdtt-server + password block above.
            if (!isWdtt) {
                SettingsDropdown(
                    label = "Провайдер (freeturn)",
                    selectedValue = draft.provider.trim().lowercase().takeIf { it in setOf("vk", "workspace") } ?: "vk",
                    options = listOf("vk", "workspace"),
                    enabled = enabled,
                    valueLabel = {
                        when (it) {
                            "workspace" -> "VK WorkSpace (гость, calls.myteam.mail.ru)"
                            else -> "VK (аккаунт VK, vk.com/call/join/...)"
                        }
                    },
                    onValueSelected = { p -> onChange { it.copy(provider = p) } },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(
                        value = draft.peerHost,
                        onValueChange = { v -> onChange { it.copy(peerHost = v) } },
                        label = LocalStrings.current.serverHost,
                        placeholder = "203.0.113.7",
                        enabled = enabled,
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier.weight(2f)
                    )
                    VkTurnField(
                        value = draft.peerPort,
                        onValueChange = { v -> onChange { it.copy(peerPort = v.filter(Char::isDigit)) } },
                        label = LocalStrings.current.port,
                        placeholder = "56000",
                        enabled = enabled,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f)
                    )
                }
                // Auto-install the free-turn-proxy server (+ WireGuard) on a VPS and fill the peer/keys
                // from the result. Gated on the same "Автоустановка на VPS" app setting as WDTT.
                if (showAutoInstall) {
                    OutlinedButton(
                        onClick = onFreeturnAutoInstall,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Установить freeturn на VPS")
                    }
                }
                SettingsDropdown(
                    label = LocalStrings.current.transportToRelay,
                    selectedValue = draft.transport.ifBlank { "tcp" },
                    options = listOf("tcp", "udp"),
                    enabled = enabled,
                    onValueSelected = { v -> onChange { it.copy(transport = v) } },
                    valueLabel = { it }
                )
            }
            // Exit outbound. WireGuard/AmneziaWG are UDP (freeturn udprelay); a proxy exit is TCP
            // (freeturn tcpfwd). The freeturn payload mode is derived from this choice in the
            // composer, so it is set here too to keep the stored draft consistent.
            SettingsDropdown(
                label = LocalStrings.current.modeTunnelPayload,
                selectedValue = draft.outbound.ifBlank { VkTurnConfig.OUTBOUND_WIREGUARD },
                options = listOf(
                    VkTurnConfig.OUTBOUND_WIREGUARD,
                    VkTurnConfig.OUTBOUND_AMNEZIAWG,
                    VkTurnConfig.OUTBOUND_PROXY,
                ),
                enabled = enabled,
                onValueSelected = { v ->
                    onChange { it.copy(outbound = v, mode = if (v == VkTurnConfig.OUTBOUND_PROXY) "tcp" else "udp") }
                },
                valueLabel = { o ->
                    when (o) {
                        VkTurnConfig.OUTBOUND_WIREGUARD -> "WireGuard (udp)"
                        VkTurnConfig.OUTBOUND_AMNEZIAWG -> "AmneziaWG (udp)"
                        else -> "Proxy · vless/trojan/ss (tcp)"
                    }
                }
            )
            // Obfuscation + stream count are freeturn-only knobs; the WDTT core sets its own obf/WRAP
            // from the password and scales via "workers" above.
            if (!isWdtt) {
                SettingsDropdown(
                    label = LocalStrings.current.obfuscationProfile,
                    selectedValue = draft.obfProfile.ifBlank { "rtpopus" },
                    // The obf profile MUST match the server (panel): rtpopus2 needs a freeturn 1.3+ server,
                    // rtpopus3 a 1.4+ one — pick one the panel/VPS also speaks, else the obf desyncs.
                    options = listOf("none", "rtpopus", "rtpopus2", "rtpopus3"),
                    enabled = enabled,
                    onValueSelected = { v -> onChange { it.copy(obfProfile = v) } },
                    valueLabel = { it }
                )
                VkTurnField(
                    value = draft.obfKey,
                    onValueChange = { v -> onChange { it.copy(obfKey = v) } },
                    label = LocalStrings.current.obfuscationKey,
                    placeholder = "64 hex characters",
                    enabled = enabled
                )
                VkTurnSwitchRow(
                    label = "Автопрохождение капчи VK",
                    checked = draft.autoCaptcha,
                    enabled = enabled,
                    onCheckedChange = { v -> onChange { it.copy(autoCaptcha = v) } }
                )
                VkTurnField(
                    value = draft.streams,
                    onValueChange = { v -> onChange { it.copy(streams = v.filter(Char::isDigit)) } },
                    label = LocalStrings.current.streamsParallel,
                    placeholder = "10 (default) — more = faster, more VK churn",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number
                )
                // Multi-server: a toggle enables running extra freeturn:// servers (one per line, up to
                // 5) ALONGSIDE the primary, load-balanced per connection. WireGuard exit only. The VK
                // call links are PARTITIONED across servers, so for a real speed gain add MORE VK call
                // links above (each server takes a share); one shared call can't be split for more speed.
                if (draft.outbound == VkTurnConfig.OUTBOUND_WIREGUARD) {
                    VkTurnSwitchRow(
                        label = "Несколько серверов (ускорение)",
                        checked = draft.freeturnMultiServer,
                        enabled = enabled,
                        onCheckedChange = { v -> onChange { it.copy(freeturnMultiServer = v) } }
                    )
                    if (draft.freeturnMultiServer) {
                        val extraLines = draft.extraFreeturnUris.split('\n')
                            .map { it.trim() }.filter { it.startsWith("freeturn://", ignoreCase = true) }
                        val overCap = extraLines.size > 5
                        OutlinedTextField(
                            value = draft.extraFreeturnUris,
                            onValueChange = { v -> onChange { it.copy(extraFreeturnUris = v) } },
                            label = { Text("Доп. серверы freeturn (до 5, по одной ссылке в строке)") },
                            placeholder = { Text("freeturn://…") },
                            enabled = enabled,
                            minLines = 2,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            if (overCap) "Слишком много серверов — будут использованы первые 5 доп. (всего 6)."
                            else "Всего серверов: ${extraLines.size + 1}. Для прироста скорости добавь больше VK-ссылок выше — они делятся между серверами.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (overCap) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // WireGuard/AmneziaWG key block — hidden for the WDTT core (keys come from the server, not the user).
    if (draft.core != VkTurnConfig.CORE_WDTT && draft.core != VkTurnConfig.CORE_CSQTT &&
        draft.outbound != VkTurnConfig.OUTBOUND_PROXY) item {
        val isAwg = draft.outbound == VkTurnConfig.OUTBOUND_AMNEZIAWG
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = if (isAwg) "AmneziaWG" else "WireGuard",
                subtitle = LocalStrings.current.wireguardSubtitle
            )
            VkTurnField(
                value = draft.wgPrivateKey,
                onValueChange = { v -> onChange { it.copy(wgPrivateKey = v.trim()) } },
                label = LocalStrings.current.privateKey,
                placeholder = "client private key (base64)",
                enabled = enabled
            )
            VkTurnField(
                value = draft.wgPeerPublicKey,
                onValueChange = { v -> onChange { it.copy(wgPeerPublicKey = v.trim()) } },
                label = LocalStrings.current.peerPublicKey,
                placeholder = "server public key (base64)",
                enabled = enabled
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VkTurnField(
                    value = draft.wgAddress,
                    onValueChange = { v -> onChange { it.copy(wgAddress = v.trim()) } },
                    label = LocalStrings.current.addressField,
                    placeholder = "10.7.1.2/32",
                    enabled = enabled,
                    modifier = Modifier.weight(2f)
                )
                VkTurnField(
                    value = draft.wgMtu,
                    onValueChange = { v -> onChange { it.copy(wgMtu = v.filter(Char::isDigit)) } },
                    label = "MTU",
                    placeholder = "1280",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VkTurnField(
                    value = draft.wgDns,
                    onValueChange = { v -> onChange { it.copy(wgDns = v.trim()) } },
                    label = LocalStrings.current.dns,
                    placeholder = "1.1.1.1",
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
                VkTurnField(
                    value = draft.listenPort,
                    onValueChange = { v -> onChange { it.copy(listenPort = v.filter(Char::isDigit)) } },
                    label = LocalStrings.current.listenPort,
                    placeholder = "9000",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VkTurnField(
                    value = draft.wgAllowedIps,
                    onValueChange = { v -> onChange { it.copy(wgAllowedIps = v.trim()) } },
                    label = LocalStrings.current.allowedIps,
                    placeholder = "0.0.0.0/0",
                    enabled = enabled,
                    modifier = Modifier.weight(2f)
                )
                VkTurnField(
                    value = draft.wgKeepalive,
                    onValueChange = { v -> onChange { it.copy(wgKeepalive = v.filter(Char::isDigit)) } },
                    label = "Keepalive",
                    placeholder = "25",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
            }
            if (isAwg) {
                // AmneziaWG obfuscation knobs (Jc/Jmin/Jmax/S1/S2/H1..H4) — must match the server.
                // H1..H4 are magic-header VALUES OR RANGES ("1000000-2000000"), which is what
                // AmneziaWG 2.0 generates, so those four fields must keep the dash — a digits-only
                // filter silently turned a pasted range into one giant number that matches nothing.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(draft.awgJc, { v -> onChange { it.copy(awgJc = v.filter(Char::isDigit)) } }, "Jc", "4", enabled, keyboardType = KeyboardType.Number, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgJmin, { v -> onChange { it.copy(awgJmin = v.filter(Char::isDigit)) } }, "Jmin", "40", enabled, keyboardType = KeyboardType.Number, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgJmax, { v -> onChange { it.copy(awgJmax = v.filter(Char::isDigit)) } }, "Jmax", "70", enabled, keyboardType = KeyboardType.Number, modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(draft.awgS1, { v -> onChange { it.copy(awgS1 = v.filter(Char::isDigit)) } }, "S1", "0", enabled, keyboardType = KeyboardType.Number, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgS2, { v -> onChange { it.copy(awgS2 = v.filter(Char::isDigit)) } }, "S2", "0", enabled, keyboardType = KeyboardType.Number, modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VkTurnField(draft.awgH1, { v -> onChange { it.copy(awgH1 = v.filter { c -> c.isDigit() || c == '-' }) } }, "H1", "1", enabled, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgH2, { v -> onChange { it.copy(awgH2 = v.filter { c -> c.isDigit() || c == '-' }) } }, "H2", "2", enabled, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgH3, { v -> onChange { it.copy(awgH3 = v.filter { c -> c.isDigit() || c == '-' }) } }, "H3", "3", enabled, modifier = Modifier.weight(1f))
                    VkTurnField(draft.awgH4, { v -> onChange { it.copy(awgH4 = v.filter { c -> c.isDigit() || c == '-' }) } }, "H4", "4", enabled, modifier = Modifier.weight(1f))
                }
            }
        }
    }

    // Proxy exit (vless/vmess/trojan/ss) — used when outbound == proxy; dialled THROUGH the
    // freeturn TCP listener (mode=tcp).
    if (draft.outbound == VkTurnConfig.OUTBOUND_PROXY) item {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = LocalStrings.current.proxyOverVkturn,
                subtitle = LocalStrings.current.proxyOverVkturnSubtitle
            )
            OutlinedTextField(
                value = draft.outboundProxyLink,
                onValueChange = { v -> onChange { it.copy(outboundProxyLink = v) } },
                label = { Text(LocalStrings.current.proxyLink) },
                placeholder = { Text("vless://… / trojan://… / ss://…") },
                enabled = enabled,
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            CoreSelector(
                selected = draft.proxyCore,
                enabled = enabled,
                onSelected = { v -> onChange { it.copy(proxyCore = v) } }
            )
        }
    }

    // Optional proxy chained ON TOP of the tunnel — WireGuard AND AmneziaWG (a proxy exit needs no
    // second hop). A toggle enables or disables it; turning it off clears the link so the composer
    // falls back to the plain tunnel.
    if (draft.outbound != VkTurnConfig.OUTBOUND_PROXY) item {
        var proxyEnabled by remember(draft.chainProxyLink.isNotBlank()) {
            mutableStateOf(draft.chainProxyLink.isNotBlank())
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = LocalStrings.current.proxyOverVkturn,
                subtitle = LocalStrings.current.proxyOverVkturnSubtitle
            )
            VkTurnSwitchRow(
                label = LocalStrings.current.enableProxy,
                checked = proxyEnabled,
                enabled = enabled,
                onCheckedChange = { on ->
                    proxyEnabled = on
                    if (!on) onChange { it.copy(chainProxyLink = "") }
                }
            )
            if (proxyEnabled) {
                OutlinedTextField(
                    value = draft.chainProxyLink,
                    onValueChange = { v -> onChange { it.copy(chainProxyLink = v) } },
                    label = { Text(LocalStrings.current.proxyLink) },
                    placeholder = { Text("vless://… / trojan://… / ss://…") },
                    enabled = enabled,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                CoreSelector(
                    selected = draft.proxyCore,
                    enabled = enabled,
                    onSelected = { v -> onChange { it.copy(proxyCore = v) } }
                )
            }
        }
    }
}

/**
 * Live install-log area shared by the WDTT and MasterDNS installer dialogs. The lines are both
 * hand-selectable (wrapped in a [SelectionContainer]) and copyable in one tap via the "Копировать"
 * button — so the user can paste the full SSH log when reporting an install problem.
 */
@Composable
internal fun InstallLogView(log: List<String>, logScroll: ScrollState) {
    if (log.isEmpty()) return
    val clipboard = LocalClipboardManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Лог установки",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
        TextButton(onClick = { clipboard.setText(AnnotatedString(log.joinToString("\n"))) }) {
            Text("Копировать")
        }
    }
    SelectionContainer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 160.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(8.dp)
                .verticalScroll(logScroll)
        ) {
            log.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = LocalContentColor.current
                )
            }
        }
    }
}

/**
 * OpenFlux editor: the carrier (Yandex Docs or a MAX call) with its coordinates, the DNS server reached
 * through the tunnel, and the exit-node auto-install. The client serves a local SOCKS5 the TUN bridge
 * consumes directly; the exit node on the VPS is the internet exit.
 */
@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.openFluxSection(
    config: OpenFluxConfig,
    enabled: Boolean,
    showAutoInstall: Boolean,
    onChange: ((OpenFluxConfig) -> OpenFluxConfig) -> Unit,
    onAutoInstall: () -> Unit
) {
    item {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "OpenFlux — туннель через сервисы",
                subtitle = "TCP-туннель до твоей выходной ноды на VPS: пакеты идут через Яндекс Документы или звонок в MAX"
            )
            VkTurnSwitchRow("Мультитранспорт: несколько каналов, при сбое — запасной", config.isSession(), enabled) { v ->
                onChange { it.withSession(v) }
            }
            if (config.isSession()) {
                OpenFluxCarriersEditor(config, enabled, onChange)
            } else {
                // All three carriers on screen at once: behind a dropdown the new-editor one went unnoticed.
                Text(
                    text = "Транспорт",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OpenFluxConfig.TRANSPORTS.forEach { transport ->
                        FilterChip(
                            selected = config.transport == transport,
                            onClick = { onChange { it.copy(transport = transport) } },
                            enabled = enabled,
                            label = {
                                Text(
                                    when (transport) {
                                        OpenFluxConfig.TRANSPORT_MAX -> "MAX (звонок)"
                                        OpenFluxConfig.TRANSPORT_VYANDEX -> "Яндекс Документы · новый редактор"
                                        OpenFluxConfig.TRANSPORT_BOARDS -> "Яндекс Доски"
                                        OpenFluxConfig.TRANSPORT_MAILRU -> "Mail.ru Документы"
                                        OpenFluxConfig.TRANSPORT_CUPS -> "cups.online (комната собеседования)"
                                        OpenFluxConfig.TRANSPORT_AVITO -> "Avito Code (комнаты)"
                                        OpenFluxConfig.TRANSPORT_TELEMOST -> "Яндекс Телемост (экспериментально)"
                                        else -> "Яндекс Документы · старый редактор"
                                    }
                                )
                            }
                        )
                    }
                }
                if (config.usesMax()) {
                    VkTurnField(
                        value = config.maxToken,
                        onValueChange = { v -> onChange { it.copy(maxToken = v.trim()) } },
                        label = "Твой токен MAX (веб)",
                        placeholder = "токен аккаунта, с которого звонит клиент",
                        enabled = enabled
                    )
                    VkTurnField(
                        value = config.maxUid,
                        onValueChange = { v -> onChange { it.copy(maxUid = v.filter(Char::isDigit)) } },
                        label = "ID аккаунта выходной ноды в MAX",
                        placeholder = "кому звонить; у ноды свой токен",
                        enabled = enabled,
                        isError = config.maxUid.isNotBlank() && config.maxUid.toLongOrNull() == null,
                        keyboardType = KeyboardType.Number
                    )
                } else {
                    OutlinedTextField(
                        value = config.docUrl,
                        onValueChange = { v -> onChange { it.copy(docUrl = v) } },
                        label = {
                            Text(
                                when (config.transport) {
                                    OpenFluxConfig.TRANSPORT_MAILRU -> "Публичная ссылка на документ Mail.ru"
                                    OpenFluxConfig.TRANSPORT_CUPS -> "Ссылка на комнату cups.online"
                                    OpenFluxConfig.TRANSPORT_AVITO -> "Список комнат Avito Code"
                                    OpenFluxConfig.TRANSPORT_TELEMOST -> "Ссылка на конференцию Телемоста"
                                    else -> "Ссылка на Яндекс Документ"
                                }
                            )
                        },
                        placeholder = {
                            Text(
                                when (config.transport) {
                                    OpenFluxConfig.TRANSPORT_MAILRU -> "https://cloud.mail.ru/public/…"
                                    OpenFluxConfig.TRANSPORT_CUPS -> "https://interview.cups.online/live-coding/…"
                                    OpenFluxConfig.TRANSPORT_AVITO -> "строка, которую напечатала выходная нода"
                                    OpenFluxConfig.TRANSPORT_TELEMOST -> "https://telemost.yandex.ru/j/…"
                                    else -> "https://docs.yandex.ru/…"
                                }
                            )
                        },
                        supportingText = {
                            Text(
                                if (config.transport == OpenFluxConfig.TRANSPORT_MAILRU) {
                                    "Документ в Облаке Mail.ru, открытый по ссылке на редактирование. Ту же ссылку получает выходная нода."
                                } else if (config.transport == OpenFluxConfig.TRANSPORT_CUPS) {
                                    "Комната live-coding на interview.cups.online. Ту же ссылку получает выходная нода."
                                } else if (config.transport == OpenFluxConfig.TRANSPORT_AVITO) {
                                    "Выходная нода сама создаёт комнаты на code.avito.ru и печатает их список — вставь его сюда. Нужны cookie аккаунта (поле ниже) на клиенте и на ноде; скорость складывается по комнатам."
                                } else if (config.transport == OpenFluxConfig.TRANSPORT_TELEMOST) {
                                    "Конференция Яндекс Телемоста: туннель идёт видео через SFU, пять линий (до ~1,5 МБ/с). Одна конференция — один клиент и одна нода; ссылку получает и нода (ей нужна версия с Телемостом — переустанови)."
                                } else if (config.transport == OpenFluxConfig.TRANSPORT_VYANDEX) {
                                    "Документ в НОВОМ редакторе Яндекса. Ту же ссылку и тот же транспорт получает выходная нода."
                                } else {
                                    "Документ в СТАРОМ редакторе Яндекса (переключается в настройках интерфейса). Ту же ссылку получает выходная нода."
                                }
                            )
                        },
                        enabled = enabled,
                        minLines = 1,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (config.usesCarrier(OpenFluxConfig.TRANSPORT_AVITO)) {
                VkTurnField(
                    value = config.avitoCookies,
                    onValueChange = { v -> onChange { it.copy(avitoCookies = v.trim()) } },
                    label = "Cookie аккаунта Avito (code.avito.ru)",
                    placeholder = "name=value; name2=value2 — из браузера, где ты вошёл на code.avito.ru",
                    enabled = enabled,
                    isError = config.avitoCookies.isBlank()
                )
            }
            VkTurnField(
                value = config.secret,
                onValueChange = { v -> onChange { it.copy(secret = v.trim()) } },
                label = "Ключ шифрования (AES-256-GCM)",
                placeholder = "секрет выходной ноды (--encryption-key-file); пусто — без шифрования",
                enabled = enabled
            )
            if (config.secret.isNotBlank()) {
                VkTurnField(
                    value = config.context,
                    onValueChange = { v -> onChange { it.copy(context = v.trim()) } },
                    label = "Контекст сессии",
                    placeholder = "пусто — из ссылки на документ, как у ноды",
                    enabled = enabled
                )
                VkTurnSwitchRow("Только Session (обязательный negotiate)", config.negotiate, enabled) { v ->
                    onChange { it.copy(negotiate = v) }
                }
            }
            VkTurnField(
                value = config.dnsServer,
                onValueChange = { v -> onChange { it.copy(dnsServer = v.trim()) } },
                label = "DNS через туннель",
                placeholder = "1.1.1.1:53; пусто — DNS устройства (утекает провайдеру)",
                enabled = enabled,
                keyboardType = KeyboardType.Uri
            )
            VkTurnSwitchRow("Подробный журнал ядра", config.debug, enabled) { v ->
                onChange { it.copy(debug = v) }
            }
            Text(
                "OpenFlux сам трафик не шифрует — остаётся только шифрование сайтов (HTTPS); для полного " +
                    "шифрования включи прокси поверх OpenFlux ниже. Скорость невысокая: это исследовательский " +
                    "туннель на случай, когда остальное заблокировано.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (showAutoInstall && !config.usesCarrier(OpenFluxConfig.TRANSPORT_AVITO)) {
                OutlinedButton(
                    onClick = onAutoInstall,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Автоустановка выходной ноды на VPS")
                }
            }
        }
    }

    // Proxy over OpenFlux — also the way to get encryption end to end: OpenFlux itself carries plain packets.
    proxyOverTunnelSection(
        tunnel = "OpenFlux",
        exitName = "выходная нода OpenFlux",
        proxyLink = config.proxyLink,
        proxyCore = config.proxyCore,
        enabled = enabled,
        onLinkChange = { v -> onChange { it.copy(proxyLink = v) } },
        onCoreChange = { v -> onChange { it.copy(proxyCore = v) } },
    )
}

/**
 * The members of a multi-transport session: type, coordinate (link / room list, or host:port for direct) and
 * priority. The highest priority that reaches the exit carries the traffic; the rest are the fallback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenFluxCarriersEditor(
    config: OpenFluxConfig,
    enabled: Boolean,
    onChange: ((OpenFluxConfig) -> OpenFluxConfig) -> Unit,
) {
    fun update(index: Int, transform: (OpenFluxCarrier) -> OpenFluxCarrier) =
        onChange { c -> c.copy(carriers = c.carriers.mapIndexed { i, m -> if (i == index) transform(m) else m }) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        config.carriers.forEachIndexed { index, carrier ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Канал ${index + 1}: ${OpenFluxConfig.carrierLabel(carrier.type)}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { onChange { c -> c.copy(carriers = c.carriers.filterIndexed { i, _ -> i != index }) } },
                        enabled = enabled
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Убрать канал")
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OpenFluxConfig.SESSION_CARRIERS.forEach { type ->
                        FilterChip(
                            selected = carrier.type == type,
                            // A type is used once: the core names a carrier after its type.
                            enabled = enabled && (carrier.type == type || config.carriers.none { it.type == type }),
                            onClick = { update(index) { it.copy(type = type) } },
                            label = { Text(OpenFluxConfig.carrierLabel(type)) }
                        )
                    }
                }
                if (carrier.type == OpenFluxConfig.TRANSPORT_DIRECT) {
                    VkTurnField(
                        value = carrier.dial,
                        onValueChange = { v -> update(index) { it.copy(dial = v.trim()) } },
                        label = "Адрес прямого порта ноды",
                        placeholder = "203.0.113.5:8445 — порт должен быть открыт на VPS",
                        enabled = enabled,
                        isError = carrier.dial.isNotBlank() && !carrier.isComplete(),
                        keyboardType = KeyboardType.Uri
                    )
                } else {
                    VkTurnField(
                        value = carrier.url,
                        onValueChange = { v -> update(index) { it.copy(url = v.trim()) } },
                        label = "Ссылка на документ / комнату",
                        placeholder = "та же, что у выходной ноды (или список комнат Avito / cups)",
                        enabled = enabled,
                        isError = carrier.url.isNotBlank() && !carrier.isComplete(),
                        keyboardType = KeyboardType.Uri
                    )
                }
                VkTurnField(
                    value = carrier.priority.toString(),
                    onValueChange = { v ->
                        update(index) { it.copy(priority = v.filter(Char::isDigit).take(4).toIntOrNull() ?: OpenFluxConfig.DEFAULT_PRIORITY) }
                    },
                    label = "Приоритет",
                    placeholder = "больше — раньше; равные делят трафик",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number
                )
            }
        }
        val free = OpenFluxConfig.SESSION_CARRIERS.firstOrNull { t -> config.carriers.none { it.type == t } }
        OutlinedButton(
            onClick = {
                if (free != null) {
                    onChange { c -> c.copy(carriers = c.carriers + OpenFluxCarrier(type = free, priority = (c.carriers.minOfOrNull { it.priority } ?: 100) - 10)) }
                }
            },
            enabled = enabled && free != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Добавить канал")
        }
        Text(
            "Все каналы стартуют сразу, трафик идёт по самому приоритетному из тех, что достучались до ноды. " +
                "Нужен ключ шифрования (ниже), а выходная нода должна быть поднята с теми же каналами " +
                "(--transports) — можно поставить её автоустановкой по SSH или импортировать ссылку openflux://.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (config.secret.isBlank()) {
            Text(
                "Без ключа шифрования мультитранспорт не запустится.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.zapretSection(
    config: ZapretConfig,
    enabled: Boolean,
    autoTuning: Boolean,
    probeResults: List<ZapretAltProbeResult>,
    lastAutoPicked: String?,
    onAutoTune: (applyWinner: Boolean) -> Unit,
    onChange: ((ZapretConfig) -> ZapretConfig) -> Unit,
) {
    item {
        val normalized = config.normalized()
        val probeMap = probeResults.associateBy { it.strategyKey }
        var altExpanded by remember { mutableStateOf(false) }
        var advancedExpanded by remember { mutableStateOf(false) }
        val selectedPreset = ZapretConfig.PRESETS.firstOrNull { it.key == normalized.strategy }
            ?: ZapretConfig.PRESETS.first()
        val selectedProbe = probeMap[selectedPreset.key]
        val selectedSubtitle = when {
            selectedProbe != null && selectedProbe.succeeded ->
                "✓ ${selectedProbe.rttMs ?: 0} мс (${selectedProbe.details})"
            selectedProbe != null ->
                "✗ Не прошёл (${selectedProbe.details})"
            else -> selectedPreset.description
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "Zapret — локальный обход DPI",
                subtitle = "Работает бесплатно без сервера: выбирайте ALT-конфиг, Автоподбор или усиленный Root-режим в расширенных настройках."
            )
            Text(
                text = "Профиль / ALT-конфиг",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            SettingsCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled && !autoTuning) {
                            altExpanded = !altExpanded
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = selectedPreset.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = selectedSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                selectedProbe != null && selectedProbe.succeeded -> MaterialTheme.colorScheme.primary
                                selectedProbe != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Icon(
                        imageVector = if (altExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (altExpanded) "Свернуть список ALT" else "Выбрать ALT-профиль",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            AnimatedVisibility(visible = altExpanded) {
                SettingsCard {
                    ZapretConfig.PRESETS.forEachIndexed { index, preset ->
                        if (index > 0) SettingsCardDivider()
                        val selected = normalized.strategy == preset.key
                        val probe = probeMap[preset.key]
                        val subtitle = when {
                            probe != null && probe.succeeded ->
                                "✓ ${probe.rttMs ?: 0} мс (${probe.details})"
                            probe != null ->
                                "✗ Не прошёл (${probe.details})"
                            else -> preset.description
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = enabled && !autoTuning) {
                                    onChange { it.withPreset(preset.key) }
                                    altExpanded = false
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        probe != null && probe.succeeded -> MaterialTheme.colorScheme.primary
                                        probe != null -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onAutoTune(true) },
                    enabled = enabled && !autoTuning,
                    modifier = Modifier.weight(1f)
                ) {
                    if (autoTuning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(if (autoTuning) "Проверка ALT…" else "Подобрать рабочий ALT")
                }
                OutlinedButton(
                    onClick = { onAutoTune(false) },
                    enabled = enabled && !autoTuning
                ) {
                    Text("Тест ALT 1–7")
                }
            }
            if (!lastAutoPicked.isNullOrBlank()) {
                Text(
                    text = lastAutoPicked,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (normalized.strategy == ZapretConfig.STRATEGY_CUSTOM) {
                VkTurnSwitchRow("Разделять TLS ClientHello (TLS Record Split)", config.tlsRecSplit, enabled) { v ->
                    onChange { it.copy(tlsRecSplit = v) }
                }
                if (config.tlsRecSplit) {
                    Text(
                        text = "Число TLS-записей",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(2 to "2 записи (SNI)", 3 to "3 записи (Агрессив.)").forEach { (cnt, lbl) ->
                            FilterChip(
                                selected = config.tlsRecCount == cnt,
                                onClick = { onChange { it.copy(tlsRecCount = cnt) } },
                                enabled = enabled,
                                label = { Text(lbl) }
                            )
                        }
                    }
                }
                VkTurnSwitchRow("Резать пакет на TCP-сегменты по SNI (Split)", config.tcpSplit, enabled) { v ->
                    onChange { it.copy(tcpSplit = v) }
                }
                if (config.tcpSplit) {
                    Text(
                        text = "Точка нарезки (Split mode)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            ZapretConfig.SPLIT_MODE_ONE to "1 байт (-s1)",
                            ZapretConfig.SPLIT_MODE_ONE_PLUS_MIDSLD to "1 + середина SNI",
                            ZapretConfig.SPLIT_MODE_MIDSLD to "Середина SNI",
                            ZapretConfig.SPLIT_MODE_SNI_HOLE to "SNI-дыра (Hole)",
                            ZapretConfig.SPLIT_MODE_HOST_FAKE to "HostFakeSplit (Zapret2)",
                            ZapretConfig.SPLIT_MODE_MULTI_SNI to "Multisplit SNI",
                            ZapretConfig.SPLIT_MODE_FIXED to "Фикс. куски",
                        ).forEach { (modeKey, modeLabel) ->
                            FilterChip(
                                selected = config.splitMode == modeKey,
                                onClick = { onChange { it.copy(splitMode = modeKey) } },
                                enabled = enabled,
                                label = { Text(modeLabel) }
                            )
                        }
                    }
                }
                VkTurnSwitchRow("Disorder TCP (TTL=1 на 1-й кусок для YouTube)", config.disorder, enabled) { v ->
                    onChange { it.copy(disorder = v) }
                }
                VkTurnSwitchRow("OOB / Urgent-байт в SNI (ByeDPI)", config.oob, enabled) { v ->
                    onChange { it.copy(oob = v) }
                }
                VkTurnSwitchRow("Обфускация HTTP Host (для сайтов без HTTPS)", config.httpHostTricks, enabled) { v ->
                    onChange { it.copy(httpHostTricks = v) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VkTurnField(
                        value = config.splitSize.toString(),
                        onValueChange = { v ->
                            val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(1, 64) ?: 1
                            onChange { it.copy(splitSize = n) }
                        },
                        label = "Размер куска (байт)",
                        placeholder = ZapretConfig.DEFAULT_SPLIT_SIZE.toString(),
                        enabled = enabled,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f)
                    )
                    VkTurnField(
                        value = config.splitDelayMs.toString(),
                        onValueChange = { v ->
                            val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(0, 25) ?: 0
                            onChange { it.copy(splitDelayMs = n) }
                        },
                        label = "Пауза (мс)",
                        placeholder = ZapretConfig.DEFAULT_SPLIT_DELAY_MS.toString(),
                        enabled = enabled,
                        keyboardType = KeyboardType.Number,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (!config.blockQuic) {
                    VkTurnField(
                        value = config.udpFakeCount.toString(),
                        onValueChange = { v ->
                            val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(0, 6) ?: 0
                            onChange { it.copy(udpFakeCount = n) }
                        },
                        label = "UDP фейк-пакеты перед потоком (0–6)",
                        placeholder = "0",
                        enabled = enabled,
                        keyboardType = KeyboardType.Number
                    )
                }
            }

            SettingsCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (advancedExpanded) "Скрыть расширенные настройки" else "Показать расширенные настройки",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (normalized.rootMode) {
                                "Root-маскировка включена (TTL=${normalized.rootFakeTtl}, SNI=${normalized.rootDecoySni})"
                            } else {
                                "Root-режим маскировки, DNS, QUIC и домены"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (normalized.rootMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = advancedExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VkTurnSwitchRow(
                        "Root-режим (NFQUEUE / WinDivert + фейки)",
                        normalized.rootMode,
                        enabled
                    ) { v ->
                        onChange { it.copy(rootMode = v) }
                    }
                    SettingsNote(
                        text = if (normalized.rootMode) {
                            "На уровне ядра/драйвера (NFQUEUE на Android/Linux, WinDivert на Windows) отправляются фейковые TLS ClientHello (TTL=${normalized.rootFakeTtl}, приманка ${normalized.rootDecoySni}) и выполняется disorder-нарезка настоящего SNI — сильно повышает пробитие YouTube/видео и ТСПУ. Без прав суперпользователя клиент автоматически останется на userspace ALT."
                        } else {
                            "На Android требует root (su), на Linux — root/pkexec (NFQUEUE), на Windows — запуск от администратора (WinDivert). Позволяет отправлять сырые фейк-пакеты с низким TTL и badsum — намного эффективнее против ТСПУ, чем обычный режим."
                        }
                    )
                    if (normalized.rootMode) {
                        OutlinedTextField(
                            value = config.rootDecoySni,
                            onValueChange = { v -> onChange { it.copy(rootDecoySni = v) } },
                            label = { Text("Фейковый SNI (приманка)") },
                            placeholder = { Text(ZapretConfig.DEFAULT_ROOT_DECOY_SNI) },
                            supportingText = { Text("Незаблокированный домен для фейковых ClientHello (например, ozon.ru или ya.ru)") },
                            singleLine = true,
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VkTurnField(
                                value = config.rootFakeTtl.toString(),
                                onValueChange = { v ->
                                    val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(1, 16)
                                        ?: ZapretConfig.DEFAULT_ROOT_FAKE_TTL
                                    onChange { it.copy(rootFakeTtl = n) }
                                },
                                label = "TTL фейков (1–16)",
                                placeholder = ZapretConfig.DEFAULT_ROOT_FAKE_TTL.toString(),
                                enabled = enabled,
                                keyboardType = KeyboardType.Number,
                                modifier = Modifier.weight(1f)
                            )
                            VkTurnField(
                                value = config.rootFakeCount.toString(),
                                onValueChange = { v ->
                                    val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(1, 5)
                                        ?: ZapretConfig.DEFAULT_ROOT_FAKE_COUNT
                                    onChange { it.copy(rootFakeCount = n) }
                                },
                                label = "Повторы фейка (1–5)",
                                placeholder = ZapretConfig.DEFAULT_ROOT_FAKE_COUNT.toString(),
                                enabled = enabled,
                                keyboardType = KeyboardType.Number,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        VkTurnSwitchRow(
                            "Искажать TCP-чексумму фейков (badsum)",
                            normalized.rootBadSum,
                            enabled
                        ) { v ->
                            onChange { it.copy(rootBadSum = v) }
                        }
                        VkTurnSwitchRow(
                            "Disorder-нарезка настоящего SNI в NFQUEUE",
                            normalized.rootSplitSni,
                            enabled
                        ) { v ->
                            onChange { it.copy(rootSplitSni = v) }
                        }
                        VkTurnSwitchRow(
                            "Zapret2 TLSMod: Padding (0x0015)",
                            normalized.tlsModPadding,
                            enabled
                        ) { v ->
                            onChange { it.copy(tlsModPadding = v) }
                        }
                        VkTurnField(
                            value = config.wssizeKb.toString(),
                            onValueChange = { v ->
                                val n = v.filter(Char::isDigit).toIntOrNull()?.coerceIn(0, 32) ?: 0
                                onChange { it.copy(wssizeKb = n) }
                            },
                            label = "Zapret2 WSSize RX (КБ, 0 = выкл, 1–32)",
                            placeholder = "0",
                            enabled = enabled,
                            keyboardType = KeyboardType.Number,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (normalized.strategy == ZapretConfig.STRATEGY_AUTO) {
                        OutlinedTextField(
                            value = config.probeTargets,
                            onValueChange = { v -> onChange { it.copy(probeTargets = v) } },
                            label = { Text("Домены для автоподбора (Авторежим)") },
                            placeholder = { Text(ZapretConfig.DEFAULT_PROBE_TARGETS) },
                            supportingText = { Text("При подключении Авторежим проверяет ALT 1–7 на этих сайтах и включает первый рабочий") },
                            singleLine = true,
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    OutlinedTextField(
                        value = config.dnsServer,
                        onValueChange = { v -> onChange { it.copy(dnsServer = v) } },
                        label = { Text("DNS (DoH или IP)") },
                        placeholder = { Text(ZapretConfig.DEFAULT_DNS_SERVER) },
                        supportingText = { Text("Помогает обойти подмену DNS у провайдера (по умолчанию Cloudflare DoH)") },
                        singleLine = true,
                        enabled = enabled,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth()
                    )
                    VkTurnSwitchRow("Блокировать QUIC (UDP/443) для YouTube/браузера", config.blockQuic, enabled) { v ->
                        onChange { it.copy(strategy = ZapretConfig.STRATEGY_CUSTOM, blockQuic = v) }
                    }
                    OutlinedTextField(
                        value = config.targets,
                        onValueChange = { v -> onChange { it.copy(targets = v) } },
                        label = { Text("Домены (необязательно)") },
                        placeholder = { Text("youtube.com, googlevideo.com, discord.com (пусто = весь трафик)") },
                        supportingText = { Text("Если пусто — обход DPI применяется ко всему TLS/HTTP трафику. Доступна только 1 локация Zapret.") },
                        enabled = enabled,
                        minLines = 1,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

private fun LazyListScope.snolcSection(
    config: SnolcConfig,
    enabled: Boolean,
    showAutoInstall: Boolean,
    onChange: ((SnolcConfig) -> SnolcConfig) -> Unit,
    onAutoInstall: () -> Unit
) {
    item {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(
                title = "snolc — туннель до своей ноды",
                subtitle = "Noise NK поверх TCP: вставь ссылку snolc:// от автоустановки или заполни поля вручную"
            )
            VkTurnField(
                value = "",
                onValueChange = { v ->
                    SnolcConfig.parseUri(v)?.let { (c, _) ->
                        onChange { it.copy(host = c.host, port = c.port, publicKey = c.publicKey) }
                    }
                },
                label = "Ссылка snolc://",
                placeholder = "snolc://host:443?key=…  (вставь — поля ниже заполнятся)",
                enabled = enabled,
                keyboardType = KeyboardType.Uri
            )
            VkTurnField(
                value = config.host,
                onValueChange = { v -> onChange { it.copy(host = v.trim()) } },
                label = "Хост ноды",
                placeholder = "IP или домен VPS",
                enabled = enabled,
                keyboardType = KeyboardType.Uri
            )
            VkTurnField(
                value = config.port.toString(),
                onValueChange = { v -> onChange { it.copy(port = v.filter(Char::isDigit).toIntOrNull() ?: 0) } },
                label = "Порт",
                placeholder = "443",
                enabled = enabled,
                keyboardType = KeyboardType.Number
            )
            VkTurnField(
                value = config.publicKey,
                onValueChange = { v -> onChange { it.copy(publicKey = v.trim()) } },
                label = "Публичный ключ ноды (hex, 64 символа)",
                placeholder = "печатает автоустановка",
                enabled = enabled,
                isError = config.publicKey.isNotBlank() && !SnolcConfig(host = "x", publicKey = config.publicKey).isComplete()
            )
            VkTurnSwitchRow("Подробный журнал ядра", config.debug, enabled) { v ->
                onChange { it.copy(debug = v) }
            }
            Text(
                "Трафик между приложением и нодой шифруется Noise; ключ ноды — секрет ссылки. " +
                    "Через ноду идёт TCP, QUIC блокируется.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (showAutoInstall) {
                OutlinedButton(
                    onClick = onAutoInstall,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Автоустановка ноды snolc на VPS")
                }
            }
        }
    }

    proxyOverTunnelSection(
        tunnel = "snolc",
        exitName = "нода snolc",
        proxyLink = config.proxyLink,
        proxyCore = config.proxyCore,
        enabled = enabled,
        onLinkChange = { v -> onChange { it.copy(proxyLink = v) } },
        onCoreChange = { v -> onChange { it.copy(proxyCore = v) } },
    )
}

/**
 * One-tap snolc exit-node installer ([rememberSnolcServerInstaller]). On success the node's `snolc://`
 * link (with its public key) is written straight back into the location.
 */
@Composable
private fun SnolcInstallDialog(
    config: SnolcConfig,
    onApplyConfig: (((SnolcConfig) -> SnolcConfig)) -> Unit,
    onDismiss: () -> Unit
) {
    val installer = rememberSnolcServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(config.host) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    var listenPort by remember { mutableStateOf(config.port.takeIf { it in 1..65535 }?.toString() ?: "443") }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()
    val succeeded = result?.isSuccess == true

    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автоустановка ноды snolc") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Подключусь к VPS по SSH, загружу snolc, создам ключи Noise и запущу ноду службой systemd. " +
                        "Если стоит ufw, открою порт. Повторная установка сохраняет ключ — старые ссылки продолжают работать.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { v -> sshPort = v.filter(Char::isDigit) },
                        label = { Text("Порт SSH") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp)
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                OutlinedTextField(
                    value = listenPort,
                    onValueChange = { v -> listenPort = v.filter(Char::isDigit) },
                    label = { Text("Порт ноды snolc (TCP)") },
                    supportingText = { Text("443 меньше всего привлекает внимание") },
                    singleLine = true,
                    enabled = !running,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let { err ->
                    Text(
                        err.message ?: "Ошибка установки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (succeeded) {
                    Text(
                        "Нода запущена; ссылка записана в локацию:\n" + result?.getOrNull().orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = !running && ip.isNotBlank() && listenPort.toIntOrNull() in 1..65535 &&
                        (if (useKey) sshKey.isNotBlank() else password.isNotBlank()),
                    onClick = {
                        running = true
                        result = null
                        log.clear()
                        scope.launch {
                            val res = installer.install(
                                SnolcInstallOptions(
                                    host = ip.trim(),
                                    sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                                    login = login.ifBlank { "root" },
                                    sshPassword = if (useKey) "" else password,
                                    sshKey = if (useKey) sshKey else "",
                                    sshKeyPassphrase = if (useKey) keyPassphrase else "",
                                    listenPort = listenPort.toInt(),
                                )
                            ) { line -> log.add(line) }
                            res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            res.getOrNull()?.let { uri ->
                                SnolcConfig.parseUri(uri)?.let { (c, _) ->
                                    onApplyConfig { it.copy(host = c.host, port = c.port, publicKey = c.publicKey) }
                                }
                            }
                            result = res
                            running = false
                        }
                    }
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            val canManage = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
            fun sshOpts() = SnolcInstallOptions(
                host = ip.trim(),
                sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                login = login.ifBlank { "root" },
                sshPassword = if (useKey) "" else password,
                sshKey = if (useKey) sshKey else "",
                sshKeyPassphrase = if (useKey) keyPassphrase else "",
            )
            ServerDialogDismissActions(
                running = running,
                canManage = canManage,
                succeeded = succeeded,
                onRestart = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(sshOpts()) { line -> log.add(line) }
                    }
                },
                onUninstall = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(sshOpts()) { line -> log.add(line) }
                    }
                },
                onDismiss = onDismiss,
            )
        }
    )
}

/**
 * One-tap WDTT server installer. Collects SSH access to the VPS and, on confirm, connects over SSH,
 * uploads the bundled wdtt-server binary matching the VPS architecture and runs it as a systemd
 * service ([rememberWdttServerInstaller]). Progress is streamed live into a log area. The WDTT
 * listener port + connection password come from the location draft (the password MUST match what
 * the location uses — the WRAP key derives from it on both sides).
 */
@Composable
private fun WdttInstallDialog(
    draft: VkTurnDraft,
    onApplyDraft: (((VkTurnDraft) -> VkTurnDraft)) -> Unit,
    onDismiss: () -> Unit
) {
    val installer = rememberWdttServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(draft.wdttPeer) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    // WDTT server params are editable here (prefilled from the location draft). On success they're
    // written back into the draft so the location and the server stay in sync — the WRAP key derives
    // from the password on both sides, so a mismatch silently fails to connect.
    var wdttPortText by remember { mutableStateOf(draft.wdttPort.ifBlank { "56000" }) }
    var wdttPass by remember { mutableStateOf(draft.wdttPassword) }
    var dns by remember { mutableStateOf(draft.wgDns.ifBlank { "1.1.1.1" }) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()

    val port = wdttPortText.ifBlank { "56000" }.toIntOrNull()?.takeIf { it in 1..65535 } ?: 56000
    val succeeded = result?.isSuccess == true

    // Keep the log view pinned to the newest line as it streams in.
    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автоустановка qWDTT на VPS") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Подключусь к VPS по SSH и поставлю сервер qWDTT его штатным установщиком на порту $port " +
                        "(старый WDTT/WDTT Plus удалю, занятый порт заменю свободным). " +
                        "Порт, пароль и DNS можно изменить ниже — они сохранятся в настройки локации.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { v -> sshPort = v.filter(Char::isDigit) },
                        label = { Text("Порт") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp)
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = wdttPass,
                        onValueChange = { wdttPass = it },
                        label = { Text("Пароль WDTT") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = wdttPortText,
                        onValueChange = { v -> wdttPortText = v.filter(Char::isDigit) },
                        label = { Text("Порт WDTT") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = dns,
                    onValueChange = { dns = it.trim() },
                    label = { Text("DNS для клиента") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                if (wdttPass.isBlank()) {
                    Text(
                        "Укажи «Пароль WDTT» — он должен совпадать с паролем локации.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let { err ->
                    Text(
                        err.message ?: "Ошибка установки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (succeeded) {
                    Text(
                        result?.getOrNull().orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = !running && ip.isNotBlank() &&
                        (if (useKey) sshKey.isNotBlank() else password.isNotBlank()) && wdttPass.isNotBlank(),
                    onClick = {
                        running = true
                        result = null
                        log.clear()
                        // Persist the edited server params back into the location draft so the client
                        // connects with the exact port/password/DNS the server was just launched with.
                        onApplyDraft { d ->
                            d.copy(
                                wdttPeer = ip.trim(),
                                wdttPort = port.toString(),
                                wdttPassword = wdttPass,
                                wgDns = dns.ifBlank { "1.1.1.1" }
                            )
                        }
                        scope.launch {
                            val res = installer.install(
                                WdttInstallOptions(
                                    host = ip.trim(),
                                    sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                                    login = login.ifBlank { "root" },
                                    sshPassword = if (useKey) "" else password,
                                    sshKey = if (useKey) sshKey else "",
                                    sshKeyPassphrase = if (useKey) keyPassphrase else "",
                                    wdttPort = port,
                                    wdttPassword = wdttPass,
                                    dns = dns.ifBlank { "1.1.1.1" },
                                )
                            ) { line -> log.add(line) }
                            // Fold the final error into the log too, so the copied log includes it.
                            res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            // The server moved to a free port (the requested one was taken): the
                            // location has to dial that one.
                            res.getOrNull()?.port?.takeIf { it != port }?.let { actual ->
                                wdttPortText = actual.toString()
                                onApplyDraft { d -> d.copy(wdttPort = actual.toString()) }
                            }
                            // Same for the Raw port, when it could not take the default.
                            res.getOrNull()?.rawPort?.takeIf { it > 0 }?.let { raw ->
                                onApplyDraft { d ->
                                    d.copy(wdttPlus = d.wdttPlus.copy(
                                        rawPort = raw.takeIf { it != WdttPlusOptions.DEFAULT_RAW_PORT } ?: 0
                                    ))
                                }
                            }
                            result = res.map { it.message }
                            running = false
                        }
                    }
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            val canManage = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
            fun sshOpts() = WdttInstallOptions(
                host = ip.trim(),
                sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                login = login.ifBlank { "root" },
                sshPassword = if (useKey) "" else password,
                sshKey = if (useKey) sshKey else "",
                sshKeyPassphrase = if (useKey) keyPassphrase else "",
                wdttPassword = "",
            )
            ServerDialogDismissActions(
                running = running,
                canManage = canManage,
                succeeded = succeeded,
                onRestart = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(sshOpts()) { line -> log.add(line) }
                    }
                },
                onUninstall = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(sshOpts()) { line -> log.add(line) }
                    }
                },
                onDismiss = onDismiss,
            )
        }
    )
}

/** csqtt core knobs ([CsqttOptions]), collapsed unless something differs from the defaults. */
@Composable
private fun CsqttAdvanced(
    options: CsqttOptions,
    enabled: Boolean,
    onChange: ((CsqttOptions) -> CsqttOptions) -> Unit
) {
    var expanded by remember { mutableStateOf(options != CsqttOptions()) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        VkTurnSwitchRow("Расширенные настройки csqtt", expanded, enabled) { expanded = it }
        if (!expanded) return@Column

        VkTurnSwitchRow("Маскировка под видео (иначе — под аудио)", options.obfsVideo, enabled) { v ->
            onChange { it.copy(obfsVideo = v) }
        }
        VkTurnSwitchRow("TURN по TCP/TLS (если сеть режет UDP к VK, напр. Ростелеком)", options.turnTcp, enabled) { v ->
            onChange { it.copy(turnTcp = v) }
        }
        SettingsDropdown(
            label = "Отпечаток TLS для VK",
            selectedValue = options.fingerprint.ifBlank { CsqttOptions.DEFAULT_FINGERPRINT },
            options = CsqttOptions.FINGERPRINTS,
            enabled = enabled,
            onValueSelected = { v -> onChange { it.copy(fingerprint = v) } },
            valueLabel = { it }
        )
        VkTurnSwitchRow("Старый анонимный путь VK (legacy, с капчей)", options.vkAuthLegacy, enabled) { v ->
            onChange { it.copy(vkAuthLegacy = v) }
        }
        VkTurnSwitchRow("Больше воркеров, чем 27 на звонок", options.redistribute, enabled) { v ->
            onChange { it.copy(redistribute = v) }
        }
        VkTurnField(
            value = options.clientIds,
            onValueChange = { v -> onChange { it.copy(clientIds = v.filter { c -> c.isDigit() || c == ',' }) } },
            label = "VK client id (через запятую)",
            placeholder = "пусто — 8202606,6287487",
            enabled = enabled,
            keyboardType = KeyboardType.Number
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VkTurnField(
                value = options.turnHost,
                onValueChange = { v -> onChange { it.copy(turnHost = v.trim()) } },
                label = "IP TURN (вручную)",
                placeholder = "пусто — от VK",
                enabled = enabled,
                keyboardType = KeyboardType.Uri,
                modifier = Modifier.weight(2f)
            )
            VkTurnField(
                value = options.turnPort,
                onValueChange = { v -> onChange { it.copy(turnPort = v.filter(Char::isDigit)) } },
                label = "Порт",
                placeholder = "авто",
                enabled = enabled,
                keyboardType = KeyboardType.Number,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = "Капча VK решается автоматически (Rust-решатель); ручной WebView-режим csqtt в YPtun пока не поддержан.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * One-tap csqtt server installer. Collects SSH access to the VPS and, on confirm, connects over SSH,
 * uploads the bundled csqtt server for the VPS architecture plus the project's own deploy.sh and runs
 * it ([rememberCsqttServerInstaller]). Progress streams live into a log area. The connection password
 * and the ports come from the location draft and are written back on success (the password MUST match
 * on both sides — the WRAP key derives from it); the web panel login is shown once, in the result.
 */
@Composable
private fun CsqttInstallDialog(
    draft: VkTurnDraft,
    onApplyDraft: (((VkTurnDraft) -> VkTurnDraft)) -> Unit,
    onDismiss: () -> Unit
) {
    val installer = rememberCsqttServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(draft.csqttPeer) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    var peerPortText by remember { mutableStateOf(draft.csqttPort.ifBlank { "46000" }) }
    var webPortText by remember { mutableStateOf("46002") }
    var csqttPass by remember { mutableStateOf(draft.csqttPassword) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()

    val peerPort = peerPortText.ifBlank { "46000" }.toIntOrNull()?.takeIf { it in 1..65535 } ?: 46000
    val webPort = webPortText.ifBlank { "46002" }.toIntOrNull()?.takeIf { it in 1..65535 } ?: 46002
    val succeeded = result?.isSuccess == true

    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автоустановка csqtt на VPS") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Подключусь к VPS по SSH и поставлю сервер csqtt его штатным установщиком (порт $peerPort/udp, " +
                        "веб-панель $webPort/tcp). Занятый порт заменю свободным. Пароль и порт сохранятся в настройки локации.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { v -> sshPort = v.filter(Char::isDigit) },
                        label = { Text("Порт") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp)
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                OutlinedTextField(
                    value = csqttPass,
                    onValueChange = { csqttPass = it.filterNot(Char::isWhitespace) },
                    label = { Text("Пароль csqtt") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = peerPortText,
                        onValueChange = { v -> peerPortText = v.filter(Char::isDigit) },
                        label = { Text("Порт csqtt (udp)") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = webPortText,
                        onValueChange = { v -> webPortText = v.filter(Char::isDigit) },
                        label = { Text("Порт веб-панели") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                if (csqttPass.isBlank()) {
                    Text(
                        "Укажи «Пароль csqtt» — он должен совпадать с паролем локации.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let { err ->
                    Text(
                        err.message ?: "Ошибка установки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (succeeded) {
                    Text(
                        result?.getOrNull().orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = !running && ip.isNotBlank() &&
                        (if (useKey) sshKey.isNotBlank() else password.isNotBlank()) && csqttPass.isNotBlank(),
                    onClick = {
                        running = true
                        result = null
                        log.clear()
                        // Persist the edited server params into the location draft so the client connects
                        // with the exact port/password the server was just launched with.
                        onApplyDraft { d ->
                            d.copy(csqttPeer = ip.trim(), csqttPort = peerPort.toString(), csqttPassword = csqttPass)
                        }
                        scope.launch {
                            val res = installer.install(
                                CsqttInstallOptions(
                                    host = ip.trim(),
                                    sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                                    login = login.ifBlank { "root" },
                                    sshPassword = if (useKey) "" else password,
                                    sshKey = if (useKey) sshKey else "",
                                    sshKeyPassphrase = if (useKey) keyPassphrase else "",
                                    peerPort = peerPort,
                                    webPort = webPort,
                                    password = csqttPass,
                                )
                            ) { line -> log.add(line) }
                            res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            // The server moved to a free port: the location has to dial that one.
                            res.getOrNull()?.peerPort?.takeIf { it != peerPort }?.let { actual ->
                                peerPortText = actual.toString()
                                onApplyDraft { d -> d.copy(csqttPort = actual.toString()) }
                            }
                            result = res.map { it.message }
                            running = false
                        }
                    }
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            val canManage = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
            fun sshOpts() = CsqttInstallOptions(
                host = ip.trim(),
                sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                login = login.ifBlank { "root" },
                sshPassword = if (useKey) "" else password,
                sshKey = if (useKey) sshKey else "",
                sshKeyPassphrase = if (useKey) keyPassphrase else "",
                password = "",
            )
            ServerDialogDismissActions(
                running = running,
                canManage = canManage,
                succeeded = succeeded,
                onRestart = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(sshOpts()) { line -> log.add(line) }
                    }
                },
                onUninstall = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(sshOpts()) { line -> log.add(line) }
                    }
                },
                onDismiss = onDismiss,
            )
        }
    )
}

/** Android-only one-tap Turnable relay + WireGuard deployment. */
@Composable
internal fun TurnableInstallDialog(
    draft: VkTurnDraft,
    onApplyDraft: (((VkTurnDraft) -> VkTurnDraft)) -> Unit,
    onDismiss: () -> Unit,
) {
    val installer = rememberTurnableServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(draft.peerHost) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    var relayPortText by remember { mutableStateOf(draft.peerPort.ifBlank { "56000" }) }
    var callId by remember { mutableStateOf(draft.vkLink.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }.orEmpty()) }
    var peersText by remember { mutableStateOf("5") }
    var dns by remember { mutableStateOf(draft.wgDns.ifBlank { "1.1.1.1" }) }
    var running by remember { mutableStateOf(false) }
    var removed by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()
    val relayPort = relayPortText.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 56000
    val peers = peersText.toIntOrNull()?.coerceIn(1, 32) ?: 5
    val hasAccess = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
    val canInstall = !running && hasAccess && callId.matches(Regex("[A-Za-z0-9_-]{3,256}"))
    val canRemove = !running && hasAccess
    val succeeded = result?.isSuccess == true

    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    fun options(requireCall: Boolean = true) = TurnableInstallOptions(
        host = ip.trim(),
        sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
        login = login.ifBlank { "root" },
        sshPassword = if (useKey) "" else password,
        sshKey = if (useKey) sshKey else "",
        sshKeyPassphrase = if (useKey) keyPassphrase else "",
        turnablePort = relayPort,
        callId = if (requireCall) callId.trim() else "unused",
        peers = peers,
        dns = dns.ifBlank { "1.1.1.1" },
    )

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автоустановка Turnable на VPS") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "Загружу Turnable, создам relay/mpath-конфиг и WireGuard-выход. " +
                        "Клиентская turnable:// ссылка и ключи WireGuard подставятся автоматически.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { sshPort = it.filter(Char::isDigit) },
                        label = { Text("Порт SSH") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(100.dp),
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                OutlinedTextField(
                    value = callId,
                    onValueChange = { callId = it.trim().filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' } },
                    label = { Text("VK call id") },
                    placeholder = { Text("123456789") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = relayPortText,
                        onValueChange = { relayPortText = it.filter(Char::isDigit) },
                        label = { Text("Порт Turnable") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = peersText,
                        onValueChange = { peersText = it.filter(Char::isDigit) },
                        label = { Text("Peer-соединения") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = dns,
                    onValueChange = { dns = it.trim() },
                    label = { Text("DNS WireGuard") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                )
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let {
                    Text(it.message ?: "Ошибка Turnable", color = MaterialTheme.colorScheme.error)
                }
                if (succeeded) {
                    Text(
                        result?.getOrNull().orEmpty() + if (removed) "" else "\nКонфиг и ключи подставлены в локацию.",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = canInstall,
                    onClick = {
                        running = true; removed = false; result = null; log.clear()
                        scope.launch {
                            val install = installer.install(options()) { log.add(it) }
                            install.getOrNull()?.let { ok ->
                                onApplyDraft { current ->
                                    current.copy(
                                        core = VkTurnConfig.CORE_TURNABLE,
                                        turnableConfig = ok.clientConfig,
                                        outbound = VkTurnConfig.OUTBOUND_WIREGUARD,
                                        peerHost = ip.trim(),
                                        peerPort = ok.turnablePort.toString(),
                                        wgPrivateKey = ok.clientWgPrivateKey,
                                        wgPeerPublicKey = ok.serverWgPublicKey,
                                        wgAddress = ok.clientWgAddress,
                                        wgDns = dns.ifBlank { "1.1.1.1" },
                                        wgMtu = "1200",
                                    )
                                }
                            }
                            install.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            result = install.map { it.status }
                            running = false
                        }
                    },
                ) {
                    if (running) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            val canManage = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
            ServerDialogDismissActions(
                running = running,
                canManage = canManage,
                succeeded = succeeded,
                onRestart = {
                    removed = false
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(options(requireCall = false)) { log.add(it) }
                    }
                },
                onUninstall = {
                    removed = true
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(options(requireCall = false)) { log.add(it) }
                    }
                },
                onDismiss = onDismiss,
            )
        },
    )
}

/**
 * One-tap free-turn-proxy server installer. Collects SSH access to the VPS + the public freeturn
 * port, and on confirm connects over SSH, uploads the bundled freeturn-server binary, provisions a
 * persistent WireGuard exit and runs the server as a systemd service ([rememberFreeturnServerInstaller]).
 * Progress streams live into a log area. On success the returned obf key + WireGuard keys are written
 * straight into the location draft (peer/keys), so the freeturn:// link is rebuilt by the composer.
 */
@Composable
private fun FreeturnInstallDialog(
    draft: VkTurnDraft,
    onApplyDraft: (((VkTurnDraft) -> VkTurnDraft)) -> Unit,
    onDismiss: () -> Unit
) {
    val installer = rememberFreeturnServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(draft.peerHost) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    // freeturn public listener port (the freeturn:// peer port); prefilled from the draft or 56000.
    var ftPortText by remember { mutableStateOf(draft.peerPort.ifBlank { "56000" }) }
    var dns by remember { mutableStateOf(draft.wgDns.ifBlank { "1.1.1.1" }) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    // Последняя операция была удалением — тогда не врём про «ключи подставлены в локацию».
    var removed by remember { mutableStateOf(false) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()

    val port = ftPortText.ifBlank { "56000" }.toIntOrNull()?.takeIf { it in 1..65535 } ?: 56000
    // Obfuscation profile the server is launched with — must match what the client uses. Editable;
    // prefilled from the location draft (default rtpopus). rtpopus2/3 need a freeturn 1.3+/1.4+ server,
    // which the bundled binary is, so all are installable.
    var obfProfile by remember { mutableStateOf(draft.obfProfile.ifBlank { "rtpopus" }) }
    // Чем поднимать выход на VPS. AmneziaWG прячет сам туннель ВНУТРИ TURN-релея (Jc/S1/S2/H1-H4
    // генерируются на сервере и приезжают в локацию), ставится userspace-бинарником amneziawg-go —
    // ядерный модуль и awg-tools не нужны. Требует /dev/net/tun, как и обычный WireGuard.
    var exit by remember { mutableStateOf(FreeturnExit.WireGuard) }
    val succeeded = result?.isSuccess == true
    // Установка и удаление требуют одного и того же: адреса и доступа по SSH.
    val canRun = !running && ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())

    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Установка freeturn на VPS") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Подключусь к VPS по SSH, подниму выход (${if (exit == FreeturnExit.AmneziaWG) "AmneziaWG" else "WireGuard"}) " +
                        "и запущу free-turn-proxy сервер на порту $port (obf $obfProfile). " +
                        "Ключи и obf-key подставятся в локацию.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { v -> sshPort = v.filter(Char::isDigit) },
                        label = { Text("Порт") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp)
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ftPortText,
                        onValueChange = { v -> ftPortText = v.filter(Char::isDigit) },
                        label = { Text("Порт freeturn") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = dns,
                        onValueChange = { dns = it.trim() },
                        label = { Text("DNS клиента") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                }
                SettingsDropdown(
                    label = "Выход на VPS",
                    selectedValue = exit.name,
                    options = FreeturnExit.entries.map { it.name },
                    enabled = !running,
                    onValueSelected = { picked ->
                        exit = FreeturnExit.entries.first { it.name == picked }
                    },
                    valueLabel = { if (it == FreeturnExit.AmneziaWG.name) "AmneziaWG (обфускация)" else "WireGuard" }
                )
                // Обфускация: профиль, с которым стартует сервер (rtpopus / rtpopus2 / rtpopus3).
                // Должен совпадать с клиентом — на успехе он подставляется в локацию.
                SettingsDropdown(
                    label = LocalStrings.current.obfuscationProfile,
                    selectedValue = obfProfile,
                    options = listOf("rtpopus", "rtpopus2", "rtpopus3"),
                    enabled = !running,
                    onValueSelected = { obfProfile = it },
                    valueLabel = { it }
                )
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let { err ->
                    Text(
                        err.message ?: "Ошибка установки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (succeeded) {
                    Text(
                        result?.getOrNull().orEmpty() +
                            if (removed) "" else "\nКлючи подставлены в локацию.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = canRun,
                    onClick = {
                        running = true
                        result = null
                        removed = false
                        log.clear()
                        scope.launch {
                            val res = installer.install(
                                FreeturnInstallOptions(
                                    host = ip.trim(),
                                    sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                                    login = login.ifBlank { "root" },
                                    sshPassword = if (useKey) "" else password,
                                    sshKey = if (useKey) sshKey else "",
                                    sshKeyPassphrase = if (useKey) keyPassphrase else "",
                                    freeturnPort = port,
                                    obfProfile = obfProfile,
                                    dns = dns.ifBlank { "1.1.1.1" },
                                    exit = exit,
                                )
                            ) { line -> log.add(line) }
                            // On success, write the obf key + WireGuard keys into the draft; the composer
                            // rebuilds the freeturn:// link + the WG outbound from these fields.
                            res.getOrNull()?.let { ok ->
                                onApplyDraft { d ->
                                    val base = d.copy(
                                        outbound = if (ok.awg != null) VkTurnConfig.OUTBOUND_AMNEZIAWG
                                        else VkTurnConfig.OUTBOUND_WIREGUARD,
                                        mode = "udp",
                                        obfProfile = obfProfile,
                                        obfKey = ok.obfKey,
                                        peerHost = ip.trim(),
                                        peerPort = ok.freeturnPort.toString(),
                                        wgPrivateKey = ok.clientWgPrivateKey,
                                        wgPeerPublicKey = ok.serverWgPublicKey,
                                        wgAddress = ok.clientWgAddress,
                                        wgDns = dns.ifBlank { "1.1.1.1" },
                                    )
                                    // Параметры AmneziaWG обязаны совпасть с сервером до единого числа,
                                    // поэтому берём ровно те, что он сгенерировал, а не дефолты.
                                    ok.awg?.let { a ->
                                        base.copy(
                                            // MTU выставляем явно: туннель едет внутри TURN, и на
                                            // дефолтных 1420 полноразмерный кадр режется по дороге.
                                            // Столько же ставит себе сервер и берёт сам freeturn.
                                            wgMtu = "1280",
                                            awgJc = a.jc, awgJmin = a.jmin, awgJmax = a.jmax,
                                            awgS1 = a.s1, awgS2 = a.s2,
                                            awgH1 = a.h1, awgH2 = a.h2, awgH3 = a.h3, awgH4 = a.h4,
                                        )
                                    } ?: base
                                }
                            }
                            res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            result = res.map { it.status }
                            running = false
                        }
                    }
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            fun ftOpts() = FreeturnInstallOptions(
                host = ip.trim(),
                sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                login = login.ifBlank { "root" },
                sshPassword = if (useKey) "" else password,
                sshKey = if (useKey) sshKey else "",
                sshKeyPassphrase = if (useKey) keyPassphrase else "",
                freeturnPort = port,
            )
            ServerDialogDismissActions(
                running = running,
                canManage = canRun,
                succeeded = succeeded,
                onRestart = {
                    removed = false
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(ftOpts()) { line -> log.add(line) }
                    }
                },
                onUninstall = {
                    removed = true
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(ftOpts()) { line -> log.add(line) }
                    }
                },
                onDismiss = onDismiss,
            )
        }
    )
}

/**
 * One-tap MasterDnsVPN server installer. Collects SSH access to the VPS plus the UDP port, tunnel
 * domain and cipher, and on confirm connects over SSH, uploads the bundled server binary, generates a
 * persistent encryption key and runs it as a systemd service ([rememberMasterDnsServerInstaller]).
 * Progress streams live into a log area. On success the key + domain + cipher + resolver
 * (`host:port`, direct mode) are written straight into the location.
 */
@Composable
private fun MasterDnsInstallDialog(
    config: MasterDnsConfig,
    onApplyConfig: (((MasterDnsConfig) -> MasterDnsConfig)) -> Unit,
    onDismiss: () -> Unit
) {
    val installer = rememberMasterDnsServerInstaller()
    val scope = rememberCoroutineScope()
    var ip by remember { mutableStateOf(config.resolverHosts().firstOrNull().orEmpty()) }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var useKey by remember { mutableStateOf(false) }
    var sshKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    var udpPortText by remember { mutableStateOf(MasterDnsInstallOptions.DEFAULT_UDP_PORT.toString()) }
    var domain by remember {
        mutableStateOf(config.domainList().firstOrNull() ?: MasterDnsInstallOptions.DEFAULT_DOMAIN)
    }
    var encryptionMethod by remember { mutableStateOf(config.encryptionMethod) }
    var regenerateKey by remember { mutableStateOf(false) }
    var dnsUpstream by remember { mutableStateOf(MasterDnsInstallOptions.DEFAULT_DNS_UPSTREAM) }
    var allowCompression by remember { mutableStateOf(true) }
    var freePort by remember { mutableStateOf(false) }
    var debugLog by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<String>?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()

    val udpPort = udpPortText.ifBlank { "5300" }.toIntOrNull()?.takeIf { it in 1..65535 }
        ?: MasterDnsInstallOptions.DEFAULT_UDP_PORT
    val succeeded = result?.isSuccess == true

    androidx.compose.runtime.LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logScroll.scrollTo(logScroll.maxValue)
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автоустановка MasterDNS на VPS") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Подключусь к VPS по SSH, загружу MasterDNS-сервер, сгенерирую ключ шифрования и запущу его на " +
                        "UDP-порту $udpPort — сервер сам работает выходом в интернет. Ключ, домен и резолвер " +
                        "($ip:$udpPort) подставятся в локацию.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it.trim() },
                    label = { Text("IP/хост VPS") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = sshPort,
                        onValueChange = { v -> sshPort = v.filter(Char::isDigit) },
                        label = { Text("Порт") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp)
                    )
                }
                SshAuthFields(
                    useKey = useKey,
                    onUseKeyChange = { useKey = it },
                    password = password,
                    onPasswordChange = { password = it },
                    privateKey = sshKey,
                    onPrivateKeyChange = { sshKey = it },
                    passphrase = keyPassphrase,
                    onPassphraseChange = { keyPassphrase = it },
                    enabled = !running,
                )
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = domain,
                        onValueChange = { domain = it.trim() },
                        label = { Text("Домен туннеля") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = udpPortText,
                        onValueChange = { v -> udpPortText = v.filter(Char::isDigit) },
                        label = { Text("UDP-порт") },
                        singleLine = true,
                        enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                MasterDnsEncryptionSelector(
                    selected = encryptionMethod,
                    enabled = !running,
                    onSelected = { encryptionMethod = it }
                )
                OutlinedTextField(
                    value = dnsUpstream,
                    onValueChange = { dnsUpstream = it },
                    label = { Text("DNS сервера на выходе") },
                    supportingText = { Text("Куда VPS шлёт DNS-запросы из туннеля") },
                    singleLine = true,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                )
                VkTurnSwitchRow("Разрешить сжатие (ZSTD/LZ4/ZLIB)", allowCompression, !running, inCard = false) { allowCompression = it }
                VkTurnSwitchRow("Новый ключ шифрования (старые клиенты отвалятся)", regenerateKey, !running, inCard = false) { regenerateKey = it }
                VkTurnSwitchRow("Освободить порт, если занят другой службой", freePort, !running, inCard = false) { freePort = it }
                VkTurnSwitchRow("Подробный журнал сервера (DEBUG)", debugLog, !running, inCard = false) { debugLog = it }
                InstallLogView(log, logScroll)
                result?.exceptionOrNull()?.let { err ->
                    Text(
                        err.message ?: "Ошибка установки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (succeeded) {
                    Text(
                        result?.getOrNull().orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            if (succeeded) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = !running && ip.isNotBlank() &&
                        (if (useKey) sshKey.isNotBlank() else password.isNotBlank()) && domain.isNotBlank(),
                    onClick = {
                        running = true
                        result = null
                        log.clear()
                        scope.launch {
                            val res = installer.install(
                                MasterDnsInstallOptions(
                                    host = ip.trim(),
                                    sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                                    login = login.ifBlank { "root" },
                                    sshPassword = if (useKey) "" else password,
                                    sshKey = if (useKey) sshKey else "",
                                    sshKeyPassphrase = if (useKey) keyPassphrase else "",
                                    udpPort = udpPort,
                                    domain = domain.trim(),
                                    encryptionMethod = encryptionMethod,
                                    regenerateKey = regenerateKey,
                                    dnsUpstream = dnsUpstream,
                                    allowCompression = allowCompression,
                                    freePort = freePort,
                                    logLevel = if (debugLog) "DEBUG" else "INFO",
                                )
                            ) { line -> log.add(line) }
                            res.getOrNull()?.let { ok ->
                                onApplyConfig { c ->
                                    c.copy(
                                        domains = domain.trim(),
                                        encryptionKey = ok.encryptionKey,
                                        encryptionMethod = encryptionMethod,
                                        resolvers = "${ip.trim()}:$udpPort"
                                    )
                                }
                            }
                            res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
                            result = res.map { "${it.message}\nКлюч и резолвер подставлены в локацию." }
                            running = false
                        }
                    }
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (running) "Выполняется…" else "Установить / Обновить")
                }
            }
        },
        dismissButton = {
            val canManage = ip.isNotBlank() && (if (useKey) sshKey.isNotBlank() else password.isNotBlank())
            fun sshOpts() = MasterDnsInstallOptions(
                host = ip.trim(),
                sshPort = sshPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22,
                login = login.ifBlank { "root" },
                sshPassword = if (useKey) "" else password,
                sshKey = if (useKey) sshKey else "",
                sshKeyPassphrase = if (useKey) keyPassphrase else "",
                udpPort = udpPort,
                domain = domain.trim().ifBlank { MasterDnsInstallOptions.DEFAULT_DOMAIN },
            )
            ServerDialogDismissActions(
                running = running,
                canManage = canManage,
                succeeded = succeeded,
                onRestart = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.restart(sshOpts()) { line -> log.add(line) }
                    }
                },
                onUninstall = {
                    scope.launchServerAction(log, { running = it }, { result = it }) {
                        installer.uninstall(sshOpts()) { line -> log.add(line) }
                    }
                },
                onDismiss = onDismiss,
            )
        }
    )
}

/**
 * A VK call field is only wrong when it holds an http(s) URL that is NOT a call-join link. A BARE
 * HASH is fine: both cores normalize it the same way (`wdtt/group.go` `normalizeVKJoinHash`), and the
 * qwdtt:// quick link delivers hashes, not links — flagging those painted every imported field red.
 */
private fun isBadVkCallLink(value: String): Boolean {
    val v = value.trim()
    if (v.isEmpty()) return false
    val isUrl = v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)
    return isUrl &&
        !v.contains("/call/join/", ignoreCase = true) &&
        !v.contains("calls.myteam.mail.ru/join/", ignoreCase = true)
}

/**
 * VK call links: one primary field plus a toggle revealing up to 4 more (5 total). The links are
 * stored newline-joined in [value]; each extra call is an independent VK call → more bandwidth
 * (freeturn fans the tunnel's TURN streams across them).
 */
@Composable
private fun VkTurnLinksField(
    value: String,
    enabled: Boolean,
    placeholderOverride: String? = null,
    subtitleOverride: String? = null,
    onChange: (String) -> Unit
) {
    val maxLinks = 5
    // Split on commas too: a location imported from a qwdtt:// link before the parser normalized them
    // has all its hashes comma-joined in one line, which used to fill only the first field. Editing any
    // field rewrites the value newline-joined, so this also heals the stored value.
    val lines = value.split('\n', ',').map { it.trim() }
    fun line(i: Int) = lines.getOrElse(i) { "" }
    fun setLine(i: Int, v: String) {
        // Keep anything past the 5 editable fields (a qwdtt:// link may carry more hashes than that) —
        // the core takes them all, and editing one field must not silently drop the rest.
        val list = MutableList(maxOf(maxLinks, lines.size)) { line(it) }
        list[i] = v
        onChange(list.joinToString("\n").trimEnd('\n'))
    }
    var expanded by remember {
        mutableStateOf((1 until maxLinks).any { line(it).isNotBlank() })
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionTitle(
            title = LocalStrings.current.vkCallLinksSection,
            subtitle = subtitleOverride ?: LocalStrings.current.vkCallLinksSubtitle
        )
        VkTurnField(
            value = line(0),
            onValueChange = { setLine(0, it) },
            label = LocalStrings.current.vkCallLink,
            placeholder = placeholderOverride ?: "https://vk.com/call/join/…",
            enabled = enabled,
            isError = isBadVkCallLink(line(0))
        )
        VkTurnSwitchRow(LocalStrings.current.additionalCalls, expanded, enabled) { expanded = it }
        if (expanded) {
            for (i in 1 until maxLinks) {
                VkTurnField(
                    value = line(i),
                    onValueChange = { setLine(i, it) },
                    label = LocalStrings.current.vkCallLinkNumbered(i + 1),
                    placeholder = placeholderOverride ?: "https://vk.com/call/join/…",
                    enabled = enabled,
                    isError = isBadVkCallLink(line(i))
                )
            }
        }
    }
}

@Composable
private fun VkTurnField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    enabled: Boolean,
    isError: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        enabled = enabled,
        isError = isError,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = ImeAction.Next
        ),
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * Every tunable parameter of an AmneziaWG configuration as a field (Jc/Jmin/Jmax, S1..S4, H1..H4 as value OR range,
 * the I1..I5 / J1..J3 packets, Itime, MTU, keepalive, DNS, RandomTrailers/DisableCookies switches). Each edit rewrites only its own line of the INI.
 */
@Composable
private fun AwgTuningSection(
    ini: String,
    enabled: Boolean,
    onChange: (AwgIniEditor.Knob, String) -> Unit
) {
    val s = LocalStrings.current
    val byKey = AwgIniEditor.KNOBS.associateBy { it.key }
    val numberRows = listOf(
        listOf("Jc", "Jmin", "Jmax"),
        listOf("S1", "S2", "S3", "S4"),
        listOf("H1", "H2", "H3", "H4"),
        listOf("Itime", "MTU", "PersistentKeepalive"),
    )
    val rowKeys = numberRows.flatten().toSet()
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsCaption(s.awgTuningTitle)
        Text(
            s.awgTuningHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        @Composable
        fun field(knob: AwgIniEditor.Knob, modifier: Modifier) {
            if (knob.kind == AwgIniEditor.Kind.Switch) {
                VkTurnSwitchRow(
                    label = knob.key,
                    checked = AwgIniEditor.get(ini, knob.key, knob.section).lowercase() in setOf("on", "true", "1", "yes"),
                    enabled = enabled,
                    onCheckedChange = { onChange(knob, if (it) "on" else "") }
                )
                return
            }
            VkTurnField(
                value = AwgIniEditor.get(ini, knob.key, knob.section),
                onValueChange = { onChange(knob, it) },
                label = knob.key,
                placeholder = knob.hint,
                enabled = enabled,
                keyboardType = if (knob.kind == AwgIniEditor.Kind.Number) KeyboardType.Number else KeyboardType.Text,
                modifier = modifier
            )
        }
        numberRows.forEach { keys ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                keys.mapNotNull { byKey[it] }.forEach { field(it, Modifier.weight(1f)) }
            }
        }
        AwgIniEditor.KNOBS.filter { it.key !in rowKeys }.forEach { field(it, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun VkTurnSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    // On the page a switch is its own small card; inside a dialog it stays a plain row.
    inCard: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    if (inCard) {
        SettingsCard {
            SettingsCardToggle(title = label, checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(end = 12.dp)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/**
 * qWDTT core knobs ([WdttPlusOptions]). Collapsed by default and opened automatically when any of them
 * differs from the core's defaults, so a customised location shows what it changed.
 */
@Composable
private fun WdttPlusAdvanced(
    options: WdttPlusOptions,
    enabled: Boolean,
    onChange: ((WdttPlusOptions) -> WdttPlusOptions) -> Unit
) {
    var expanded by remember { mutableStateOf(options.copy(rawMode = false, rawPort = 0) != WdttPlusOptions()) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // The primary choice, so it sits outside the collapsible block.
        Text(
            text = "Режим подключения",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            listOf(false to "WG", true to "Raw").forEach { (raw, label) ->
                FilterChip(
                    selected = options.rawMode == raw,
                    onClick = { onChange { it.copy(rawMode = raw) } },
                    enabled = enabled,
                    label = { Text(label, style = MaterialTheme.typography.titleMedium) },
                    modifier = Modifier.weight(1f).height(48.dp)
                )
            }
        }
        Text(
            text = if (options.rawMode) "Raw — без WireGuard, быстрее" else "WG — WireGuard, любой сервер",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (options.rawMode) {
            VkTurnField(
                value = options.rawPort.takeIf { it > 0 }?.toString().orEmpty(),
                onValueChange = { v -> onChange { it.copy(rawPort = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) } },
                label = "Raw-порт сервера",
                placeholder = WdttPlusOptions.DEFAULT_RAW_PORT.toString(),
                enabled = enabled,
                keyboardType = KeyboardType.Number
            )
            Text(
                text = "Серверу нужен raw-порт (-listen-raw). Автоустановка его включает — сервер, " +
                    "поставленный раньше, переустановите.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SettingsDropdown(
            label = "Авторизация (источник TURN)",
            selectedValue = options.authMode.trim().lowercase().takeIf { it in setOf("teams", "account", "anonymous") } ?: "",
            options = listOf("", "teams", "account", "anonymous"),
            enabled = enabled,
            valueLabel = {
                when (it) {
                    "teams" -> "VK Teams (без аккаунта и ссылки)"
                    "account" -> "Аккаунт VK (веб-сессия и ссылка)"
                    "anonymous" -> "Анонимно по ссылке звонка"
                    else -> "Авто (VK Teams или аккаунт VK)"
                }
            },
            onValueSelected = { mode -> onChange { it.copy(authMode = mode) } },
        )
        VkTurnSwitchRow("Расширенные настройки qWDTT", expanded, enabled) { expanded = it }
        if (!expanded) return@Column

        VkTurnSwitchRow("TURN по TCP (если сеть режет UDP к VK, напр. Ростелеком)", options.rtNetworkMode, enabled) { v ->
            onChange { it.copy(rtNetworkMode = v) }
        }
        SettingsDropdown(
            label = "Маскировка трафика (RTP-obfs)",
            selectedValue = options.obfsMode.ifBlank { if (options.obfsVideo) "video" else "audio" },
            options = listOf("audio", "video", "unified"),
            enabled = enabled,
            valueLabel = {
                when (it) {
                    "unified" -> "Голос + видео (unified)"
                    "video" -> "Видео"
                    else -> "Аудио"
                }
            },
            onValueSelected = { mode -> onChange { it.copy(obfsMode = mode, obfsVideo = mode == "video") } },
        )
        SettingsDropdown(
            label = "DNS для VK",
            selectedValue = options.goDns.ifBlank { "yandex" },
            options = listOf("yandex", "cloudflare", "google", "doh-yandex", "doh-cloudflare", "doh-google"),
            enabled = enabled,
            onValueSelected = { v -> onChange { it.copy(goDns = if (v == "yandex") "" else v) } },
            valueLabel = { it }
        )
        VkTurnSwitchRow("Старый анонимный путь VK (legacy)", options.vkAnonLegacy, enabled) { v ->
            onChange { it.copy(vkAnonLegacy = v) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VkTurnField(
                value = options.turnHost,
                onValueChange = { v -> onChange { it.copy(turnHost = v.trim()) } },
                label = "IP TURN (вручную)",
                placeholder = "пусто — от VK",
                enabled = enabled,
                keyboardType = KeyboardType.Uri,
                modifier = Modifier.weight(2f)
            )
            VkTurnField(
                value = options.turnPort,
                onValueChange = { v -> onChange { it.copy(turnPort = v.filter(Char::isDigit)) } },
                label = "Порт",
                placeholder = "авто",
                enabled = enabled,
                keyboardType = KeyboardType.Number,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Per-location advanced options for the chosen proxy core (mux / TFO / sniff / TLS fragment). */
@Composable
private fun AdvancedCoreSection(
    core: ProxyCore,
    advanced: AdvancedCoreConfig,
    enabled: Boolean,
    onChange: ((AdvancedCoreConfig) -> AdvancedCoreConfig) -> Unit
) {
    var expanded by remember { mutableStateOf(advanced != AdvancedCoreConfig()) }
    val coreName = if (core == ProxyCore.Xray) "Xray" else "sing-box"
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        VkTurnSwitchRow(LocalStrings.current.advancedCoreSettings(coreName), expanded, enabled) { expanded = it }
        if (expanded) {
            VkTurnSwitchRow(LocalStrings.current.muxMultiplex, advanced.muxEnabled, enabled) { v ->
                onChange { it.copy(muxEnabled = v) }
            }
            if (advanced.muxEnabled) {
                if (core == ProxyCore.SingBox) {
                    SettingsDropdown(
                        label = LocalStrings.current.muxProtocol,
                        selectedValue = advanced.muxProtocol.ifBlank { "h2mux" },
                        options = listOf("h2mux", "smux", "yamux"),
                        enabled = enabled,
                        onValueSelected = { v -> onChange { it.copy(muxProtocol = v) } },
                        valueLabel = { it }
                    )
                }
                VkTurnField(
                    value = advanced.muxMaxStreams.toString(),
                    onValueChange = { v ->
                        onChange { it.copy(muxMaxStreams = v.filter(Char::isDigit).toIntOrNull() ?: 8) }
                    },
                    label = LocalStrings.current.maxStreamsField,
                    placeholder = "8",
                    enabled = enabled,
                    keyboardType = KeyboardType.Number
                )
            }
            VkTurnSwitchRow("TCP Fast Open", advanced.tcpFastOpen, enabled) { v -> // technical term, kept
                onChange { it.copy(tcpFastOpen = v) }
            }
            VkTurnSwitchRow(LocalStrings.current.sniffDestination, advanced.sniff, enabled) { v ->
                onChange { it.copy(sniff = v) }
            }
            VkTurnSwitchRow(LocalStrings.current.tlsFragmentXray, advanced.tlsFragment, enabled) { v ->
                onChange { it.copy(tlsFragment = v) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CoreSelector(
    selected: ProxyCore,
    enabled: Boolean,
    singBoxLocked: Boolean = false,
    onSelected: (ProxyCore) -> Unit
) {
    val options = listOf(ProxyCore.Auto, ProxyCore.SingBox, ProxyCore.Xray)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SectionTitle(
            title = LocalStrings.current.coreSection,
            subtitle = if (singBoxLocked) {
                LocalStrings.current.coreSubtitleXrayOnly
            } else {
                LocalStrings.current.coreSubtitle
            }
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, core ->
                // sing-box is disabled for xhttp / FakeDNS configs (xray-core only).
                val itemEnabled = enabled && !(singBoxLocked && core == ProxyCore.SingBox)
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    selected = selected == core,
                    onClick = { onSelected(core) },
                    enabled = itemEnabled,
                    label = {
                        Text(
                            text = coreLabel(core),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    }
}

/**
 * Payload cipher for the MasterDNS tunnel. It is not a preference — it has to match the server's
 * DATA_ENCRYPTION_METHOD exactly, or every packet decodes to noise and the tunnel simply never comes up.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MasterDnsEncryptionSelector(
    selected: Int,
    enabled: Boolean,
    onSelected: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Шифрование (как на сервере)",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MasterDnsConfig.ENCRYPTION_LABELS.forEachIndexed { value, label ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelected(value) },
                    enabled = enabled,
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }
    }
}

/**
 * The two knobs worth surfacing from MasterDNS's large tuning surface: how resolvers are picked, and
 * how many copies of each packet go out. Everything else keeps the upstream defaults.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MasterDnsTuningRow(
    config: MasterDnsConfig,
    enabled: Boolean,
    onChange: ((MasterDnsConfig) -> MasterDnsConfig) -> Unit
) {
    val usingPool = config.usesSmartPool()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!usingPool) {
            Text(
                text = "Выбор резолверов",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MASTER_DNS_BALANCING_LABELS.forEach { (value, label) ->
                    FilterChip(
                        selected = config.balancingStrategy == value,
                        onClick = { onChange { it.copy(balancingStrategy = value) } },
                        enabled = enabled,
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }
        Text(
            text = "Дублирование пакетов",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val dupDefaultLabel = if (usingPool) "Авто (3× в пуле)" else "По умолчанию"
            listOf(0 to dupDefaultLabel, 1 to "1×", 2 to "2×", 3 to "3×", 4 to "4×").forEach { (value, label) ->
                FilterChip(
                    selected = config.packetDuplication == value,
                    onClick = { onChange { it.copy(packetDuplication = value) } },
                    enabled = enabled,
                    label = { Text(label, maxLines = 1) }
                )
            }
        }
        Text(
            text = if (usingPool) {
                "Smart Pool отправляет копии запроса сразу на несколько свободных резолверов — меньше задержек при потерях."
            } else {
                "Больше копий — выше шанс доставки на рваном канале, но и трафика больше."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** RESOLVER_BALANCING_STRATEGY values worth offering; 0 keeps the upstream default. */
private val MASTER_DNS_BALANCING_LABELS = listOf(
    0 to "По умолчанию",
    1 to "Случайно",
    3 to "Мин. потери",
    4 to "Мин. задержка",
    5 to "Гибрид",
    6 to "Потери → задержка",
    8 to "По кругу среди лучших",
)

private fun coreLabel(core: ProxyCore): String = when (core) {
    ProxyCore.Auto -> stringsFor(LocalizationState.effective).coreAuto
    ProxyCore.SingBox -> "sing-box"
    ProxyCore.Xray -> "Xray"
}

/** The «Тип» row's value and the picker's names: what the traffic goes through, not the engine's code name. */
@Composable
private fun engineDisplayName(
    engine: EngineType,
    wireguard: Boolean,
    vless: Boolean,
    hysteria2: Boolean = false,
    sstp: Boolean = false,
    naive: Boolean = false
): String {
    val s = LocalStrings.current
    return when {
        wireguard -> "AmneziaWG / WireGuard"
        hysteria2 -> "Hysteria 2"
        sstp -> "SSTP"
        naive -> "NaïveProxy"
        vless -> "VLESS"
        engine == EngineType.Standard -> s.engineStandardName
        engine == EngineType.Chain -> s.engineChainName
        engine == EngineType.Stealth -> s.engineStealthName
        engine == EngineType.VkTurn -> "VK-TURN"
        engine == EngineType.MasterDns -> "MasterDNS"
        engine == EngineType.OpenFlux -> "OpenFlux"
        engine == EngineType.Zapret -> "Zapret (DPI)"
        else -> "Snolc"
    }
}

/** «Тип»: every engine with one plain line about it, grouped by what it needs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EnginePickerSheet(
    selected: EngineType,
    wireguard: Boolean,
    vless: Boolean,
    hysteria2: Boolean = false,
    sstp: Boolean = false,
    naive: Boolean = false,
    canSelectZapret: Boolean = true,
    onDismiss: () -> Unit,
    onSelected: (EngineType) -> Unit,
    onWireguard: () -> Unit,
    onVless: () -> Unit,
    onHysteria2: () -> Unit = {},
    onSstp: () -> Unit = {},
    onNaive: () -> Unit = {}
) {
    val s = LocalStrings.current
    // OpenFlux and Snolc have no iOS engine. The build platform, not UIDevice.systemName — that one reads
    // "iPadOS" on an iPad, which a check for "iOS" would miss.
    val ios = remember { org.olcbox.app.update.UpdatePlatform.current().os == "ios" }
    @Composable
    fun option(title: String, subtitle: String, isSelected: Boolean, onClick: () -> Unit) {
        SettingsCardRow(
            title = title,
            subtitle = subtitle,
            showChevron = false,
            trailing = if (isSelected) {
                {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else null,
            onClick = onClick
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(s.engineTypeTitle, style = MaterialTheme.typography.headlineSmall)
            SettingsCaption(s.engineGroupProxy)
            SettingsCard {
                option(s.engineStandardName, s.engineStandardDesc, selected == EngineType.Standard && !wireguard && !vless && !sstp && !naive && !hysteria2) { onSelected(EngineType.Standard) }
                SettingsCardDivider()
                option("VLESS", "Свой VLESS-сервер: вставьте ссылку или заполните поля вручную", vless) { onVless() }
                SettingsCardDivider()
                option("Hysteria 2", "Свой Hysteria 2 сервер (QUIC): вставьте ссылку или заполните поля вручную", hysteria2) { onHysteria2() }
                SettingsCardDivider()
                option("SSTP", "Свой SSTP-сервер: вставьте ссылку или заполните поля вручную", sstp) { onSstp() }
                SettingsCardDivider()
                option("NaïveProxy", "Свой Naïve-сервер (HTTPS/QUIC): вставьте ссылку или заполните поля вручную", naive) { onNaive() }
                SettingsCardDivider()
                option(s.engineChainName, s.engineChainDesc, selected == EngineType.Chain) { onSelected(EngineType.Chain) }
                SettingsCardDivider()
                option("AmneziaWG / WireGuard", s.engineWireguardDesc, wireguard) { onWireguard() }
            }
            SettingsCaption(s.manualViaServices)
            SettingsCard {
                option(s.engineStealthName, s.engineStealthDesc, selected == EngineType.Stealth) { onSelected(EngineType.Stealth) }
                SettingsCardDivider()
                option("VK-TURN", s.engineVkTurnDesc, selected == EngineType.VkTurn) { onSelected(EngineType.VkTurn) }
                if (!ios) {
                    SettingsCardDivider()
                    option("OpenFlux", s.engineOpenFluxDesc, selected == EngineType.OpenFlux) { onSelected(EngineType.OpenFlux) }
                }
            }
            SettingsCaption(s.manualOwnServer)
            SettingsCard {
                if (!ios) {
                    option("Snolc", s.engineSnolcDesc, selected == EngineType.Snolc) { onSelected(EngineType.Snolc) }
                    SettingsCardDivider()
                }
                option("MasterDNS", s.engineMasterDnsDesc, selected == EngineType.MasterDns) { onSelected(EngineType.MasterDns) }
                if (!ios && (canSelectZapret || selected == EngineType.Zapret)) {
                    SettingsCardDivider()
                    option("Zapret (DPI)", "Бесплатный локальный обход DPI (доступна 1 локация)", selected == EngineType.Zapret) {
                        onSelected(EngineType.Zapret)
                    }
                }
            }
        }
    }
}

/** «Установить на VPS», offered first for the engines that need your own server. */
@Composable
private fun AutoInstallCard(enabled: Boolean, onInstall: () -> Unit) {
    val s = LocalStrings.current
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudUpload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = s.autoInstallTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = s.autoInstallText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onInstall,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(s.autoInstallButton, fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = s.autoInstallOrManual,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A row with the current value that opens a short menu of choices. */
@Composable
private fun <T> ChoiceMenuRow(
    title: String,
    subtitle: String? = null,
    value: String,
    options: List<Pair<T, String>>,
    isEnabled: (T) -> Boolean = { true },
    enabled: Boolean,
    onSelected: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        SettingsCardRow(
            title = title,
            subtitle = subtitle,
            value = value,
            enabled = enabled,
            onClick = { expanded = true }
        )
        androidx.compose.material3.DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { (option, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    enabled = isEnabled(option),
                    onClick = {
                        expanded = false
                        onSelected(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun RoutingProfileRow(
    selected: String,
    profiles: List<RoutingProfile>,
    enabled: Boolean,
    onSelected: (String) -> Unit
) {
    val s = LocalStrings.current
    // "" = follow the global profile; NONE_ID = explicitly none; otherwise a specific profile id.
    val options = listOf("" to s.locationRoutingGlobalDefault, RoutingProfile.NONE_ID to s.routingProfileNone) +
        profiles.map { it.id to it.displayName() }
    ChoiceMenuRow(
        title = s.locationRoutingProfile,
        value = options.firstOrNull { it.first == selected }?.second ?: s.locationRoutingGlobalDefault,
        options = options,
        enabled = enabled,
        onSelected = onSelected
    )
}

@Composable
private fun CoreRow(
    selected: ProxyCore,
    enabled: Boolean,
    singBoxLocked: Boolean,
    onSelected: (ProxyCore) -> Unit
) {
    val s = LocalStrings.current
    ChoiceMenuRow(
        title = s.coreSection,
        subtitle = if (singBoxLocked) s.coreSubtitleXrayOnly else s.coreSubtitle,
        value = coreLabel(selected),
        options = listOf(ProxyCore.Auto, ProxyCore.SingBox, ProxyCore.Xray).map { it to coreLabel(it) },
        // sing-box is disabled for xhttp / FakeDNS configs (xray-core only).
        isEnabled = { !(singBoxLocked && it == ProxyCore.SingBox) },
        enabled = enabled,
        onSelected = onSelected
    )
}

@Composable
private fun ConnectionTypePicker(
    selectedProvider: String,
    serviceProvider: String,
    enabled: Boolean,
    onProviderSelected: (String) -> Unit
) {
    val normalizedProvider = LocationConfig.normalizeProvider(selectedProvider)
    val selectedIsJitsi = isJitsiProvider(normalizedProvider)
    val normalizedServiceProvider = LocationConfig.normalizeProvider(serviceProvider)
    val options = listOf(ConnectionType.Service, ConnectionType.Jitsi)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SectionTitle(title = LocalStrings.current.connectionType)

        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth()
        ) {
            options.forEachIndexed { index, type ->
                val selected = when (type) {
                    ConnectionType.Service -> !selectedIsJitsi
                    ConnectionType.Jitsi -> selectedIsJitsi
                }
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = options.size
                    ),
                    selected = selected,
                    onClick = {
                        onProviderSelected(
                            when (type) {
                                ConnectionType.Service -> normalizedServiceProvider
                                ConnectionType.Jitsi -> LocationConfig.PROVIDER_JITSI
                            }
                        )
                    },
                    enabled = enabled,
                    label = {
                        Text(
                            text = type.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun ProviderPicker(
    selectedProvider: String,
    enabled: Boolean,
    onProviderSelected: (String) -> Unit
) {
    val selected = LocationConfig.normalizeProvider(selectedProvider)
    val options = LocationConfig.supportedBypassProviders
        .filterNot { it == LocationConfig.PROVIDER_JITSI }

    SettingsDropdown(
        label = "Service",
        selectedValue = selected,
        options = options,
        enabled = enabled,
        onValueSelected = onProviderSelected,
        valueLabel = LocationConfig::providerDisplayName
    )
}

@Composable
private fun TransportPicker(
    selectedProvider: String,
    selectedTransport: String,
    enabled: Boolean,
    onTransportSelected: (String) -> Unit
) {
    val provider = LocationConfig.normalizeProvider(selectedProvider)
    val selected = LocationConfig.normalizeTransport(selectedTransport, provider)
    val options = LocationConfig.supportedTransportsForProvider(provider)

    SettingsDropdown(
        label = "Transport",
        selectedValue = selected,
        options = options,
        enabled = enabled,
        onValueSelected = onTransportSelected,
        valueLabel = LocationConfig::transportDisplayName
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsDropdown(
    label: String,
    selectedValue: String,
    options: List<String>,
    enabled: Boolean,
    onValueSelected: (String) -> Unit,
    valueLabel: (String) -> String
) {
    var expanded by remember { mutableStateOf(false) }
    val canExpand = enabled && options.size > 1

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (canExpand) expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = valueLabel(selectedValue),
            onValueChange = {},
            label = { Text(label) },
            enabled = enabled,
            readOnly = true,
            singleLine = true,
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, canExpand)
                .fillMaxWidth()
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(valueLabel(option)) },
                    onClick = {
                        onValueSelected(option)
                        expanded = false
                    },
                    leadingIcon = {
                        if (option == selectedValue) {
                            Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding
                )
            }
        }
    }
}

@Composable
private fun Vp8OptionsCard(
    fps: Int,
    batch: Int,
    enabled: Boolean,
    onFpsChanged: (String) -> Unit,
    onBatchChanged: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SectionTitle(
            title = LocalStrings.current.vp8Options,
            subtitle = LocalStrings.current.vp8OptionsSubtitle
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            NumericTextField(
                value = fps,
                label = "FPS",
                enabled = enabled,
                onValueChange = onFpsChanged,
                modifier = Modifier.weight(1f)
            )
            NumericTextField(
                value = batch,
                label = "Batch",
                enabled = enabled,
                onValueChange = onBatchChanged,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    enabled: Boolean,
    isError: Boolean,
    supportingText: String?,
    leadingIcon: ImageVector,
    onClear: () -> Unit,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions = KeyboardActions(),
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        enabled = enabled,
        isError = isError,
        singleLine = true,
        leadingIcon = { Icon(leadingIcon, contentDescription = null) },
        supportingText = supportingText?.let { { Text(it) } },
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            if (value.isNotEmpty() && enabled) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Default.Close, contentDescription = "Clear")
                }
            }
        }
    )
}

@Composable
private fun NumericTextField(
    value: Int,
    label: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value.takeIf { it > 0 }?.toString().orEmpty(),
        onValueChange = onValueChange,
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next
        ),
        modifier = modifier
    )
}

@Composable
private fun ActionsBar(
    modifier: Modifier = Modifier,
    showDelete: Boolean,
    isSaving: Boolean,
    isFormValid: Boolean,
    onDelete: () -> Unit,
    onSave: () -> Unit
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showDelete) {
            OutlinedIconButton(
                onClick = onDelete,
                modifier = Modifier.size(56.dp),
                enabled = !isSaving,
                shape = CircleShape,
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = "Delete")
            }

            Spacer(modifier = Modifier.width(14.dp))
        }

        Button(
            onClick = onSave,
            modifier = Modifier
                .weight(1f)
                .height(56.dp),
            enabled = !isSaving && isFormValid,
            shape = CircleShape.copy(all = androidx.compose.foundation.shape.CornerSize(28.dp))
        ) {
            if (isSaving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(Icons.Rounded.Check, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(LocalStrings.current.save, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private fun roomIdPlaceholder(provider: String): String {
    return when (LocationConfig.normalizeProvider(provider)) {
        LocationConfig.PROVIDER_TELEMOST -> "12345678901234"
        LocationConfig.PROVIDER_JAZZ -> "code:password"
        LocationConfig.PROVIDER_VK_CALLS -> "https://vk.ru/call/join/…"
        LocationConfig.PROVIDER_MTS_LINK -> "https://my.mts-link.ru/j/…/…"
        LocationConfig.PROVIDER_DION -> "https://dion.vc/event/…"
        LocationConfig.PROVIDER_KTALK -> "https://space.ktalk.ru/room"
        LocationConfig.PROVIDER_WB_STREAM -> "123e4567-e89b-12d3-a456-426614174000"
        LocationConfig.PROVIDER_JITSI -> "https://meet.example.com/room"
        else -> "room id"
    }
}

private fun roomIdLabel(provider: String): String {
    return if (isLinkRoomProvider(provider)) "Room URL" else "Room ID"
}

private fun roomKeyboardType(provider: String): KeyboardType {
    return if (isLinkRoomProvider(provider)) KeyboardType.Uri else KeyboardType.Text
}

/** Комната задаётся ссылкой, а не id: Jitsi, VK Calls, MTS Link, DION, Kontur Talk. */
private fun isLinkRoomProvider(provider: String): Boolean = when (LocationConfig.normalizeProvider(provider)) {
    LocationConfig.PROVIDER_JITSI,
    LocationConfig.PROVIDER_VK_CALLS,
    LocationConfig.PROVIDER_MTS_LINK,
    LocationConfig.PROVIDER_DION,
    LocationConfig.PROVIDER_KTALK -> true
    else -> false
}

private fun isJitsiProvider(provider: String): Boolean {
    return LocationConfig.normalizeProvider(provider) == LocationConfig.PROVIDER_JITSI
}

private enum class ConnectionType(val label: String) {
    Service("Service"),
    Jitsi("Jitsi")
}
