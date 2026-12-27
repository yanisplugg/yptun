package org.olcbox.app.ui.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** Russian plural picker: (one, few, many) by the standard ru pluralization rules. */
/** "40 s", "8 min", "1 h 5 min" from [sec], with the language's unit words. */
internal fun etaText(sec: Int, s: String, m: String, h: String): String = when {
    sec < 90 -> "${sec.coerceAtLeast(1)} $s"
    sec < 90 * 60 -> "${(sec + 30) / 60} $m"
    else -> "${sec / 3600} $h ${(sec % 3600) / 60} $m"
}

internal fun ruPlural(n: Int, one: String, few: String, many: String): String {
    val mod100 = n % 100
    val mod10 = n % 10
    return when {
        mod100 in 11..14 -> many
        mod10 == 1 -> one
        mod10 in 2..4 -> few
        else -> many
    }
}

/** Supported UI languages. [System] follows the device locale (resolved per platform). */
enum class AppLanguage(val id: String) {
    System("system"),
    English("en"),
    Russian("ru"),
    Persian("fa"),
    Chinese("zh"),
    Slovak("sk"),
    Czech("cs"),
    Belarusian("be");

    companion object {
        fun fromId(id: String?): AppLanguage = entries.firstOrNull { it.id == id } ?: System
    }
}

/** Global selected language. Set from prefs at startup; changing it recomposes the UI tree. */
object LocalizationState {
    /** The user's explicit choice (System/English/Russian). */
    var language by mutableStateOf(AppLanguage.System)
    /** What [AppLanguage.System] resolves to on this device (set by the platform layer). */
    var systemLanguage by mutableStateOf(AppLanguage.Russian)

    val effective: AppLanguage
        get() = if (language == AppLanguage.System) systemLanguage else language
}

val LocalStrings = staticCompositionLocalOf<Strings> { RuStrings }

fun stringsFor(language: AppLanguage): Strings = when (language) {
    AppLanguage.English -> EnStrings
    AppLanguage.Persian -> FaStrings
    AppLanguage.Chinese -> ZhStrings
    AppLanguage.Slovak -> SkStrings
    AppLanguage.Czech -> CsStrings
    AppLanguage.Belarusian -> BeStrings
    else -> RuStrings
}

/** All localized UI strings used by the migrated screens. */
interface Strings {
    val languageName: String

    // Bottom navigation
    val navConnection: String
    val navSettings: String

    // Home
    val connectionTime: String
    val refreshSubscriptions: String
    val configurations: String
    val labelSetup: String
    val labelStop: String
    val labelStart: String
    val addCustomLocation: String
    val addSubscription: String

    // Subscription group menu
    val groupPinToTop: String
    val groupUnpinFromTop: String
    val groupSortByPing: String
    val groupAutoUpdate: String
    val refreshThisSubscription: String
    val renameSubscription: String
    val renameSubscriptionHint: String
    val subscriptionLink: String
    val subscriptionLinkHint: String
    val subscriptionLinkReadOnlyHint: String
    val subscriptionLinkRejected: String
    val subscriptionCascadeTitle: String
    val subscriptionCascadeHint: String
    val subscriptionCascadeApply: String
    val subscriptionCascadeRemove: String
    val subscriptionCascadeRejected: String
    val subscriptionCopyJson: String
    val subscriptionJsonCopied: String
    val subscriptionJsonEmpty: String
    val exitApp: String
    val simpleModeShort: String
    val simpleModeTunnel: String
    val simpleModeProxy: String
    val simpleModeRuNoAds: String
    val simpleModeRuWithAds: String
    val simpleModeServersTitle: String
    val freeServersAvailableFmt: String
    val reorderDone: String
    val reorderButton: String
    val zapretTitle: String
    val zapretSubtitleExists: String
    val zapretSubtitleFree: String
    val zapretSubtitleFreeShort: String
    val zapretCreatedSnackbar: String
    val ownVlessDesc: String
    val ownHysteria2Desc: String
    val ownSstpDesc: String
    val ownNaiveDesc: String
    val panelSectionTitle: String
    val panelInstallTitle: String
    val panelInstallSubtitle: String
    val lockedVkAutoCallHint: String
    val lockedVkTeamsOptionalHint: String
    val lockedVkAutoCreateLabel: String
    val lockedVkAuthModeTitle: String
    val lockedAuthAuto: String
    val lockedAuthAccount: String
    val lockedAuthAnonymous: String
    val lockedRawModeLabel: String
    val lockedVideoObfsLabel: String
    val lockedTurnTcpLabel: String
    val lockedAutoCaptchaLabel: String
    val lockedTurnStreamsLabel: String
    val serverRestart: String
    val serverUninstallVps: String
    val serverClose: String
    val serverCancel: String
    val newYearThemeTitle: String
    val newYearThemeOn: String
    val newYearThemeOff: String
    val ofInstallTitle: String
    val ofInstallDescFmt: String
    val ofVpsHostLabel: String
    val ofSshLoginLabel: String
    val ofSshPortLabel: String
    val ofDirectPortSuffix: String
    val ofCupsRoomsSuffix: String
    val ofLinksSuffix: String
    val ofSecretAutoHint: String
    val ofMaxTokenLabel: String
    val ofMaxTokenHint: String
    val ofMailruLinksLabel: String
    val ofCupsRoomsLabel: String
    val ofTelemostLinksLabel: String
    val ofYandexDocLinksLabel: String
    val ofCupsPlaceholder: String
    val ofCupsSupportHint: String
    val ofMultiLinksSupportHint: String
    val ofCupsCountTitle: String
    val ofCupsCustomCountFmt: String
    val ofNodeModeTitle: String
    val ofNodeModeL3: String
    val ofNodeModeL4: String
    val ofNodeModeL3Hint: String
    val ofNodeModeL4Hint: String
    val ofInstallError: String
    val ofDone: String
    val ofRunning: String
    val ofInstallOrUpdate: String
    val edManualSetupFmt: String
    val edServerAddress: String
    val edPort: String
    val edUsername: String
    val edPassword: String
    val edPasswordAuth: String
    val edSniDefaultHost: String
    val edAlpnComma: String
    val edPortHopping: String
    val edPortHoppingPlaceholder: String
    val edObfsType: String
    val edObfsPlaceholder: String
    val edObfsPassword: String
    val edMinPacketSize: String
    val edMaxPacketSize: String
    val edUpMbps: String
    val edDownMbps: String
    val edAutoZero: String
    val edAllowInsecureTitle: String
    val edAllowInsecureSubtitle: String
    val edTransport: String
    val edSecurity: String
    val edNaiveQuicSubtitle: String
    val olcInstallTitle: String
    val olcInstallDescFmt: String
    val olcServiceLabel: String
    val olcTransportLabel: String
    val olcJitsiInstance: String
    val olcRoomsLabelFmt: String
    val olcServerDns: String
    val olcAppliedNote: String
    val pnTitleFmt: String
    val pnDescFmt: String
    val pnInstalledFmt: String
    val pnAdminUrlFmt: String
    val pnSshTunnelFmt: String
    val pnCopySsh: String
    val pnOpenPanel: String
    val pnVpsHostLabel: String
    val pnPanelPort: String
    val pnPanelDomainOpt: String
    val pnAccessTitle: String
    val pnAccessPublic: String
    val pnAdminUser: String
    val pnAdminPass: String
    val pnInstallBtn: String
    val pnInstallingBtn: String
    val pnInstallError: String
    val mdnsLbAuto: String
    val mdnsLbLowestLatency: String
    val mdnsLbRoundRobin: String
    val mdnsLbWeighted: String
    val mdnsResolversTitle: String
    val mdnsModeAuto: String
    val mdnsModeCustom: String
    val mdnsResolversFieldLabel: String
    val mdnsResolversFieldHint: String
    val mdnsSmartPoolTitle: String
    val mdnsSmartPoolReqHint: String
    val mdnsSmartPoolOptHint: String
    val mdnsAutoActiveTitle: String
    val mdnsAutoActiveDescFmt: String
    val mdnsAutoActiveNote: String
    val mdnsLbTitle: String
    val mdnsPoolSizeTitle: String
    val mdnsCountryLabel: String
    val mdnsCountryPlaceholder: String
    val vkAccountTitle: String
    val vkAccountSubtitle: String
    val addPasteSubtitle: String
    val visitSubscriptionPage: String
    // VPS installer SSH auth (password vs key).
    val sshAuthUseKey: String
    val sshPasswordLabel: String
    val sshKeyLabel: String
    val sshKeyPassphraseLabel: String
    val sshKeyLoadFromFile: String
    val telegramProxyTitle: String
    val telegramProxySubtitle: String
    val telegramProxyNotifActive: String
    val telegramProxyRegionNote: String
    val telegramProxyGenerating: String
    val telegramProxyRunning: String
    val telegramProxyError: String
    val telegramProxyLogin: String
    val telegramProxyPassword: String
    val telegramProxyCopyLink: String
    val telegramProxyLinkCopied: String
    val telegramProxyOpen: String
    val groupDelete: String

    // Delete dialogs
    val delete: String
    val cancel: String
    fun selectedCount(count: Int): String
    val deleteSubscriptionTitle: String
    fun deleteSubscriptionMessage(count: Int): String
    val deleteAllSubscriptionsTitle: String
    val deleteAllSubscriptionsMessage: String
    val deleteAllConfigsTitle: String
    val deleteLocationTitle: String
    val deleteLocationMessage: String
    val deleteAllConfigsMessage: String
    val menuDeleteAllSubscriptions: String
    val menuDeleteAllConfigs: String
    val menuAutoConnect: String
    val autoButtonLabel: String
    val autoConnectSearching: String
    val autoConnectNoServers: String
    val autoConnectFailed: String
    fun autoConnectConnected(name: String): String
    val menuDeleteUnreachable: String
    val menuDeleteDuplicates: String
    // Folders (user-created groups)
    val createFolder: String
    val folderEmpty: String
    val folderRename: String
    val folderDelete: String
    val folderDeleteTitle: String
    val folderDeleteMessage: String
    val newFolderTitle: String
    val folderNameHint: String
    val moveToFolder: String
    val removeFromFolder: String
    val chooseFolderTitle: String
    val newFolderOption: String
    val folderCreate: String
    val folderSave: String
    val deleteUnreachableTitle: String
    val deleteUnreachableMessage: String
    val deleteDuplicatesTitle: String
    val deleteDuplicatesMessage: String
    fun unreachableDeleted(count: Int): String
    fun duplicatesDeleted(count: Int): String
    val noUnreachableFound: String
    val noDuplicatesFound: String

    // Settings hub
    val settings: String
    val dynamicTheme: String
    val dynamicThemeOn: String
    val dynamicThemeOff: String
    val lightTheme: String
    val lightThemeOn: String
    val lightThemeOff: String
    val coloredPingTitle: String
    val coloredPingOn: String
    val coloredPingOff: String
    val animatedGlowTitle: String
    val animatedGlowOn: String
    val animatedGlowOff: String
    val routing: String
    val routingSubtitle: String
    val trafficSettings: String
    val trafficSettingsSubtitle: String
    val connectionSettings: String
    val connectionSettingsSubtitle: String
    val subscriptionsSharing: String
    val updates: String
    val applicationSettings: String
    val applicationSettingsSubtitle: String
    val urlSchemes: String
    val urlSchemesSubtitle: String
    val logs: String
    val logsSubtitle: String
    val info: String
    fun version(v: String): String
    fun xrayVersion(v: String): String
    fun singboxVersion(v: String): String
    fun vkturnVersion(v: String): String
    fun wdttVersion(v: String): String
    fun awgVersion(v: String): String
    fun olcrtcVersion(v: String): String
    fun coreVersion(name: String, v: String): String = "$name: $v"
    /** Localized label for a TrafficSettings domain strategy (prefer_ipv4/prefer_ipv6/ipv4_only/ipv6_only). */
    fun domainStrategyName(v: String): String
    fun hwid(v: String): String
    val community: String
    val termsOfUse: String
    val howToConnect: String
    val featuresGuideTitle: String
    val featuresGuideSubtitle: String
    val donate: String
    val donateSubtitle: String
    val donateAddressCopied: String
    val supportProjectThanks: String
    val supportCrypto: String
    val supportDonationAlertsHint: String
    val supportVpnSub: String
    val supportVpnSubHint: String
    val supportGithubStar: String
    val supportGithubStarHint: String

    // Application behavior
    val autoConnectTitle: String
    val autoConnectSubtitle: String
    val showAutoButtonTitle: String
    val showAutoButtonSubtitle: String
    val showGroupAutoPickTitle: String
    val showGroupAutoPickSubtitle: String
    val energySaverTitle: String
    val energySaverSubtitle: String
    val batteryOptTitle: String
    val batteryOptSubtitle: String
    val batteryOptDone: String
    val confirmDeleteTitle: String
    val confirmDeleteSubtitle: String
    val allowConfigEditingTitle: String
    val allowConfigEditingSubtitle: String
    val shareUniversalLinkTitle: String
    val shareUniversalLinkSubtitle: String
    val awgTuningTitle: String
    val awgTuningHint: String
    val wgProtocolTitle: String
    val wgLoadFile: String
    val wgLoaded: String
    val wgReplaceFile: String
    val wgMissingPrefix: String
    val wgConnectionTitle: String
    val language: String

    // Traffic settings
    val dns: String
    val remoteDnsLabel: String
    val remoteDns2Label: String
    val directDnsLabel: String
    val dnsFormatsHint: String
    val domainStrategy: String
    val multiplexing: String
    val useMux: String
    val useMuxSubtitle: String
    val muxMaxConnections: String
    val fragmentation: String
    val useFragment: String
    val useFragmentSubtitle: String
    val fragmentPackets: String
    val fragmentLength: String
    val fragmentInterval: String
    val mtuLabel: String
    val blockRuDomains: String
    val blockRuDomainsSubtitle: String
    val fakeDnsTitle: String
    val fakeDnsSubtitle: String
    val saveAndApply: String

    // Routing
    val routingTitle: String
    val bypassLan: String
    val bypassLanSubtitle: String
    val showSystemApps: String
    val bypassRussia: String
    val bypassRussiaSubtitle: String
    val bypassChina: String
    val bypassChinaSubtitle: String
    val blockAds: String
    val blockAdsSubtitle: String
    val directDomains: String
    val blockedDomains: String
    val domainsPlaceholder: String
    val presets: String
    val presetRuDirect: String
    val presetCnDirect: String
    val presetIrDirect: String get() = "Iran direct"
    val presetAdsBlock: String
    val presetRuAds: String
    val presetAllVpn: String
    val presetReset: String
    val sbRoutingAdvanced: String
    val sbRoutingAdvancedDesc: String
    val sbRouteRulesLabel: String
    val sbRuleSetLabel: String
    val sbInvalidJsonArray: String

    // Routing tabs + manual (v2rayNG-style) rules
    val routingTabSimple: String
    val routingTabRules: String
    val routingTabHapp: String
    val routingShareAllButton: String
    val routingShareAllTitle: String
    val routingShareAllDesc: String
    val routingExportCopy: String
    val routingImportPaste: String
    val routingImportApply: String
    val routingImportInvalid: String
    val routingRulesTitle: String
    val routingRulesDesc: String
    val routingRulesEmpty: String
    val routingRuleAdd: String
    val routingRuleEdit: String
    val routingRuleDelete: String
    val routingRuleName: String
    val routingRuleOutbound: String
    val routingRuleDomains: String
    val routingRuleIps: String
    val routingRuleSource: String
    val routingRulePort: String
    val routingRuleSourcePort: String
    val routingRuleNetwork: String
    val routingRuleNetworkType: String
    val netTypeWifi: String
    val netTypeCellular: String
    val netTypeEthernet: String
    val netTypeOther: String
    val routingRuleProtocol: String
    val routingRuleClient: String
    val routingRuleMetered: String
    val routingRuleClashMode: String
    val routingRuleApps: String
    val routingRulePackageRegex: String
    val routingRuleEnabled: String
    val routingRuleNetworkAny: String
    val routingOutProxy: String
    val routingOutDirect: String
    val routingOutBlock: String
    val routingRuleAction: String
    val routingActionRoute: String
    val routingActionRouteOptions: String
    val routingActionSniff: String
    val routingActionResolve: String
    val routingActionHijackDns: String
    val routingActionReject: String

    // Routing profiles (Happ-style)
    val routingProfiles: String
    val routingProfilesSubtitle: String
    val routingProfileGlobal: String
    val routingProfileNone: String
    val routingProfileGlobalHint: String
    val routingProfileAdd: String
    // Ready-made profiles in the "add profile" dialog. Defaulted so a locale without a translation
    // falls back to English instead of failing the build.
    val routingPresets: String get() = "Presets"
    val routingPresetChina: String get() = "China direct"
    val routingPresetChinaDesc: String get() = "Chinese sites and IPs go direct, everything else through the proxy"
    val routingPresetIran: String get() = "Iran direct"
    val routingPresetIranDesc: String get() = "Iranian sites and IPs go direct, everything else through the proxy"
    val routingProfileDnsHint: String get() = "DNS of this profile (empty — use the traffic settings)"
    val routingProfileImportLink: String
    val routingProfilePasteHint: String
    val routingProfileNewName: String
    val routingProfileName: String
    val routingProfileDelete: String
    val routingProfileShare: String
    val routingProfileGlobalProxy: String
    val routingProfileGlobalProxyDesc: String
    val routingProfileRouteOrder: String
    val routingProfileDomainStrategy: String
    val routingExpert: String
    val routingExpertDesc: String
    val routingExpertInherit: String
    val routingExpertSniffing: String
    val routingExpertSniffingDesc: String
    val routingExpertRouteOnly: String
    val routingExpertRouteOnlyDesc: String
    val routingExpertResolve: String
    val routingExpertResolveDesc: String
    val routingProxySites: String
    val routingProxyIp: String
    val routingDirectSites: String
    val routingDirectIp: String
    val routingBlockSites: String
    val routingBlockIp: String
    val routingSelectorsHint: String
    val routingIpSelectorsHint: String
    val routingGeoDatabases: String
    val routingGeoDatabasesDesc: String
    val routingGeoUpdate: String
    val routingGeoUpdating: String
    val routingGeoNever: String
    val routingGeoipUrl: String
    val routingGeositeUrl: String
    val routingProfileSaved: String
    val routingProfileImported: String
    val routingProfileInvalidLink: String
    val routingProfileEmpty: String
    fun routingGeoUpdated(ts: String): String
    fun routingProfileRuleCount(n: Int): String
    val locationRoutingProfile: String
    val locationRoutingGlobalDefault: String

    // URL schemes
    val urlSchemeAddConfig: String
    val urlSchemeAddSubscription: String
    val urlSchemeControl: String
    val copy: String

    // Add configuration sheet
    val addConnection: String
    val addConnectionSubtitle: String
    val scanQr: String
    val scanQrSubtitle: String
    val pasteLink: String
    val pasteLinkSubtitle: String
    val importFile: String
    val importFileSubtitle: String
    val freeServers: String
    val freeServersSubtitle: String
    val freeServersLoading: String
    val freeServersWaitNotice: String
    val selectAll: String
    val deselectAll: String
    val freeServersDisclaimer: String
    val freeServersSourceNotice: String
    val freeServersWarpAll: String
    val freeServersWarpAllHint: String
    fun addSelectedServers(count: Int): String
    fun freeServersImported(working: Int, total: Int): String
    fun freeServersProgressText(checked: Int, total: Int, found: Int): String
    val freeServersStopKeep: String
    val freeServersToBackground: String
    val pingPause: String
    val pingResume: String
    val pingRestart: String
    val pingPausedLabel: String
    fun pingProgress(done: Int, total: Int, alive: Int): String
    fun etaLeft(sec: Int): String
    val freeServersContinue: String
    fun freeServersContinueLeft(n: Int): String
    val freeServersNothingYet: String
    val updateSubscriptionsAction: String
    val updateSubscriptionsSubtitle: String
    val createCustomLocation: String
    val createCustomLocationSubtitle: String

    // Connection / split tunneling
    val connectionMode: String
    val socks5Proxy: String
    val securedSocksProxy: String
    val securedSocksProxySubtitle: String
    val securedSocksProxyOff: String
    val setSystemProxyTitle: String
    val setSystemProxyOn: String
    val setSystemProxyOff: String
    val splitTunneling: String
    val routingBehavior: String
    val appsUsingYptun: String
    val bypassedApps: String
    val search: String
    val appListSection: String
    val endpointSection: String
    val credentialsSection: String

    // Logs / updates / subscriptions
    val applicationLogsTitle: String
    val updatesTitle: String
    fun currentVersion(v: String): String
    val checkInterval: String
    val copyFullConfig: String
    val currentConfig: String
    val subscriptionsSection: String
    val noSubscriptions: String
    val noSubscriptionsSubtitle: String

    // SOCKS5 form
    val listenAddress: String
    val listenAddressRequired: String
    val savingRestarts: String
    val unsavedChange: String
    val port: String
    val portRequired: String
    val username: String
    val password: String
    val generatedPassword: String
    val passwordRequired: String
    val usernameRequired: String
    val regeneratePassword: String
    val save: String
    val share: String

    // App list
    val searchApps: String
    val noApps: String
    val noMatchingApps: String
    val noAppsHint: String
    val noMatchHint: String
    val noAppListNeeded: String
    val everyAppSameRoute: String

    // Updates extra
    val lastCheck: String
    val notCheckedYet: String
    val checkNow: String

    // Connection mode / split tunnel descriptions
    val fullTunnel: String
    val localSocksProxy: String
    val systemVpnInterface: String
    val localSocksEndpoint: String
    val allApps: String
    val selectedAppsOnly: String
    val bypassSelected: String
    val everyAppUsesYptun: String
    val chooseAppsUseYptun: String
    val chooseAppsBypass: String
    // Split-tunnel counts / status / detail (раздельное туннелирование)
    fun appsCount(n: Int): String
    fun useYptunCount(n: Int): String
    fun onlyUseYptunCount(n: Int): String
    fun onlyCount(n: Int): String
    fun bypassedCount(n: Int): String
    fun bypassYptunCount(n: Int): String
    val allAppsUseYptunStatus: String
    val noAppsSelectedStatus: String
    val noAppsBypassStatus: String
    val selectionRequired: String
    val noBypassedAppsValue: String
    val savedForTunMode: String
    val appliesWhenSettingsClose: String
    val tunModeRoutingRule: String
    // "Bypass RU apps" preset
    val bypassRuApps: String
    val bypassRuOn: String
    val ruBypassAccuracy: String
    val ruBypassNoMatches: String
    fun ruBypassMatchedByPackage(n: Int): String
    val ruBypassNoneSelected: String
    fun ruBypassAlreadySelected(n: Int): String
    fun ruBypassAutoBypassed(n: Int): String
    fun ruBypassAutoManual(auto: Int, manual: Int): String
    // Update download status
    val releaseChannelLabel: String
    fun downloadingAsset(name: String): String
    fun updateStage(step: Int, total: Int, title: String): String
    val updateStageDownloadPatch: String
    val updateStageDownloadInstaller: String
    val updateStageApplyPatch: String
    val updateStageInstall: String
    val updateStageRestart: String
    fun downloadFailed(error: String): String
    fun installingAsset(name: String): String
    /** Short hours label, e.g. "6 ч" / "6h" / "۶ ساعت". */
    fun hoursShort(n: Int): String

    // Theme color picker
    val themeColor: String
    val elementColor: String
    val textColor: String
    val customColorRgb: String

    // Subscriptions sharing extra
    val qrShare: String
    val refresh: String
    // Panel-advertised links (Remnawave/Happ profile-web-page-url / support-url headers)
    val subscriptionWebPage: String
    val subscriptionSupport: String

    // Experimental section
    val experimental: String
    val experimentalSubtitle: String
    val privacy: String
    val privacySubtitle: String
    val providerReportTitle: String
    val providerReportSubtitle: String
    val providerReportDetails: String
    val experimentalUnlocked: String
    val legacyUi: String
    val legacyUiSubtitle: String
    val hideSshInstall: String
    val hideSshInstallSubtitle: String
    val hideSessionButton: String
    val hideSessionButtonSubtitle: String
    val sessionTitle: String
    val sessionSubtitleExit: String
    val sessionProvider: String
    val sessionCountry: String
    val sessionCity: String
    val sessionRegion: String
    val sessionLatitude: String
    val sessionLongitude: String
    val sessionNote: String
    val sessionFailed: String
    val sessionShowIngress: String
    val sessionHideIngress: String
    val sessionIngressTitle: String
    val sessionIngressServer: String
    val sessionIngressPort: String
    val sessionIngressProtocol: String
    val sessionIngressTransport: String
    val sessionIngressWarp: String
    val sessionIngressNote: String
    val speedTestTitle: String
    val speedTestSubtitle: String
    val speedTestAgain: String
    val speedPing: String
    val speedDownload: String
    val speedUpload: String
    val speedMbps: String
    val speedMs: String
    val speedTestFailed: String
    val notifSpeed: String
    val notifSpeedSubtitle: String
    val notifPingTitle: String
    val notifPingSubtitle: String
    val notifPingWord: String
    val notifPingSourceTitle: String
    val notifPingSourceLast: String
    val notifPingSourceAuto: String
    val notifPingIntervalLabel: String
    val speedOnHomeTitle: String
    val speedOnHomeSubtitle: String
    val roomsInNotifTitle: String
    val roomsInNotifSubtitle: String
    val notifySubExpiryTitle: String
    val notifySubExpirySubtitle: String
    val panelAnnouncementsTitle: String
    val panelAnnouncementsSubtitle: String
    val vpsAutoInstallTitle: String
    val vpsAutoInstallSubtitle: String
    val hideEndpointWhenDescriptionTitle: String
    val hideEndpointWhenDescriptionSubtitle: String
    val twoColumnLayoutTitle: String
    val twoColumnLayoutSubtitle: String
    val showSubscriptionExpiryTitle: String
    val showSubscriptionExpirySubtitle: String
    val showSubscriptionDescriptionTitle: String
    val showSubscriptionDescriptionSubtitle: String
    val subscriptionDescriptionLinesTitle: String
    val subscriptionDescriptionLinesUnlimited: String
    val showSubscriptionIconsTitle: String
    val showSubscriptionIconsSubtitle: String
    val subscriptionUserAgentLabel: String
    val subscriptionUserAgentSubtitle: String
    val uaModeBoth: String
    val uaModeHapp: String
    val uaModeYptun: String
    val uaModeV2raytun: String
    val sendDeviceInfoTitle: String
    val sendDeviceInfoSubtitle: String
    val globalEngineLabel: String
    val globalEngineSubtitle: String
    val globalEngineAuto: String
    val telemostCookiesDescription: String
    val useTelemostCookies: String
    val useTelemostCookiesSubtitle: String
    val hideTunTitle: String
    val hideTunSubtitle: String
    val hideTunDisclaimer: String
    val hideModuleRebootTitle: String
    val hideModuleRebootMessage: String
    val rebootNow: String
    val rebootLater: String
    val hideModuleInstalled: String
    val hideModuleActive: String
    val hideModuleFailed: String
    val hideModuleDisabled: String
    val shareHotspotTitle: String
    val shareHotspotSubtitle: String
    val shareHotspotDisclaimer: String
    val rootGranted: String
    val rootDenied: String
    val telemostCookieHeader: String
    val cookiesLoaded: String
    val cookiesReadFailed: String
    val loadFromFile: String

    // Notification / toasts
    val notifConnected: String
    fun notifConnectedMode(mode: String): String
    val notifWaitingNetwork: String
    val notifReconnecting: String
    val notifWaitingTransport: String
    val notifConnecting: String
    val notifAddLocation: String
    val notifAddProxy: String
    val notifAddVkLink: String
    val notifConnectionFailed: String
    val notifTunnelFailed: String
    val notifVpnTunnelError: String
    val notifSplitTunnelError: String
    val notifStop: String
    val notifVkCaptcha: String

    // Home-screen widget (rendered from a BroadcastReceiver, so it reads these instead of R.string).
    val widgetDisconnected: String
    val widgetNoLocation: String
    val widgetSettingsTitle: String
    val widgetTheme: String
    val widgetThemeDark: String
    val widgetThemeLight: String
    val widgetThemeTransparent: String
    val widgetOpacity: String
    val widgetCorners: String
    val widgetCornersSmall: String
    val widgetCornersMedium: String
    val widgetCornersRound: String
    val widgetAccent: String
    val widgetShowSpeed: String
    val widgetShowControls: String
    val widgetDone: String
    val vkCaptchaTitle: String
    /** Linux proxy mode without GNOME/KDE: the local proxy runs, but nothing points the system at it. */
    fun proxyManualSetup(httpHostPort: String): String
    val noFileSelected: String
    val qrImported: String
    val importedFromLink: String
    val qrNotRecognized: String
    fun cannotOpenFilePicker(msg: String): String
    val configCopied: String
    val copied: String
    val qrTooLarge: String
    val shareScanOrCopy: String
    val closeAction: String

    // Desktop: administrator rights for TUN mode, and a conflicting VPN client
    val adminRightsTitle: String
    val tunNeedsAdminBody: String
    val restartAsAdmin: String
    val otherVpnDetectedTitle: String
    fun otherVpnDetectedBody(names: String): String
    val closeOtherVpn: String
    val connectAnyway: String

    // VK call link dialog
    val vkCallLink: String
    fun vkCallLinkBody(name: String): String
    val next: String
    val later: String
    val download: String
    val updateAvailable: String
    val sizeUnknown: String

    // Logs detail
    val noLogEntries: String
    fun logEntriesCount(n: Int): String

    // Location settings
    val locationSettingsTitle: String
    val lockedLocationNotice: String
    val settingsSearchHint: String
    val settingsSearchEmpty: String
    val proxyLinkOrConfig: String
    val proxyLink: String
    val fieldName: String
    val locationNamePlaceholder: String
    val engineSection: String
    val proxySection: String
    val proxySectionSubtitle: String
    // Standard/Chain cascade: a main proxy (always on) + an optional second proxy chained on top.
    val mainProxySection: String
    val additionalProxySection: String
    val additionalProxySubtitle: String
    val enableAdditionalProxy: String
    val secondProxySameAsMain: String
    val enableWarp: String
    val warpModeSection: String
    val warpModeClient: String
    val warpModeServer: String
    val warpModeClientSubtitle: String
    val warpModeServerSubtitle: String
    val warpProtocolSection: String
    val warpProtocolWg: String
    val warpProtocolAwg: String
    val warpProtocolWgSubtitle: String
    val warpProtocolAwgSubtitle: String
    val warpResetConfigButton: String
    val warpResetConfigSuccess: String
    val freeturnTransportSection: String
    val freeturnTransportSubtitle: String
    val wireguardSubtitle: String
    val proxyOverVkturn: String
    val proxyOverVkturnSubtitle: String
    val enableProxy: String
    val vkCallLinksSection: String
    val vkCallLinksSubtitle: String
    fun vkCallLinkNumbered(n: Int): String
    val additionalCalls: String
    val coreSection: String
    val coreSubtitle: String
    val coreSubtitleXrayOnly: String
    val connectionType: String
    val vp8Options: String
    val vp8OptionsSubtitle: String

    // Snackbars
    fun subscriptionsUpdatedCount(n: Int): String
    val subscriptionsUpdated: String
    val subscriptionsUpdateFailed: String
    val subscriptionDeleted: String
    val subscriptionsDeleted: String
    val configsDeleted: String

    // Home location picker
    val customLocations: String
    val addRelaySetup: String
    val importHint: String
    val importedFromClipboard: String

    // Ping / connectivity
    val pingOffline: String
    val pingOnline: String
    val pingChecking: String
    val pingVerify: String
    val connectivityCheck: String

    // Ping settings (how inbounds are probed)
    val pingSettings: String
    val pingSettingsSubtitle: String
    val pingMethod: String
    val pingTarget: String
    val pingTargetHint: String
    val savePingResultsTitle: String
    val savePingResultsSubtitle: String
    val showAliveCountTitle: String
    val showAliveCountSubtitle: String
    val showPingControlsTitle: String
    val showPingControlsSubtitle: String
    val pingThreadsTitle: String
    val pingThreadsSubtitle: String
    val appearanceTitle: String
    val appearanceSubtitle: String
    val appIconHint: String
    val appIconWithCat: String
    val appIconNoCat: String
    val appIconNames: List<String>
    val pingTimeoutTitle: String
    val pingTimeoutSubtitle: String
    val pingPrecisionTitle: String
    val pingPrecisionSubtitle: String
    val pingPrecisionSingle: String
    val pingPrecisionDouble: String
    val pingPrecisionTriple: String
    fun secondsShort(n: Int): String
    val freeServersLimitTitle: String
    val freeServersLimitSubtitle: String
    val freeServersPagesTitle: String
    val freeServersPagesSubtitle: String
    val freeServersLimitUnlimited: String
    val pingModeAuto: String
    val pingModeTcp: String
    val pingModeIcmp: String
    val pingModeProxyGet: String
    val pingModeProxyHead: String
    val pingResultLabel: String
    val pingResultTime: String
    val pingResultIcon: String
    val pingResultBoth: String

    // QR scanner
    val scanQrTitle: String
    val readyToScan: String
    val subscriptionOrLocationUri: String
    val cameraPermissionDenied: String
    val cameraUnavailable: String

    // Updates status / share
    val upToDate: String
    fun latestAlreadyDownloaded(channel: String): String
    fun channelUpdateAvailable(channel: String, version: String): String
    fun checkingChannel(channel: String): String
    val updateServiceUnavailable: String
    val updateCheckFailed: String
    val allowInstallUpdates: String
    val locationQr: String
    val subscriptionQr: String
    val subscriptionUpdated: String
    val subscriptionNotUpdated: String
    /** Subscription end-date line, e.g. "до 03.05.2099 20:59:00 · осталось 26630 дн.". */
    fun subscriptionExpiry(dateTime: String, daysLeft: Long): String
    /** Auto-refresh interval taken from the subscription, e.g. "Обновление каждые 6 ч". */
    fun subscriptionEvery(hours: Int): String
    /** Second header line showing the last successful refresh, e.g. "обновлена 05.06.2026 14:30:00". */
    fun subscriptionUpdatedAt(dateTime: String): String
    /** Optional expiry line under the refresh line, e.g. "до 03.05.2099". */
    fun subscriptionUntil(date: String): String
    /** Accessibility label for the red "expiring soon" warning badge. */
    val subscriptionExpiringSoon: String
    /** Full expiry detail shown when tapping the warning badge, e.g. "до 06.06.2026 14:30:00 · через 1 дн.". */
    fun subscriptionExpiryFull(dateTime: String, daysLeft: Long): String
    /** Banner above the nav bar when a newer GitHub release exists. */
    val updateBannerTitle: String
    val updateBannerAction: String
    /** Offer-sheet button: download the APK by hand from the GitHub release page. */
    val updateManual: String

    // Connect blocked reasons
    val addLocationFirst: String
    val completeActiveLocationFirst: String
    val addValidLocationFirst: String

    // Custom-location fields & advanced toggles
    val encryptionKey: String
    val serverHost: String
    val transportToRelay: String
    val modeTunnelPayload: String
    val obfuscationProfile: String
    val obfuscationKey: String
    val streamsParallel: String
    val privateKey: String
    val peerPublicKey: String
    val addressField: String
    val listenPort: String
    val allowedIps: String
    val muxMultiplex: String
    val muxProtocol: String
    val maxStreamsField: String
    val sniffDestination: String
    val tlsFragmentXray: String
    val coreAuto: String
    fun advancedCoreSettings(core: String): String
    val settingsSectionConnection: String
    val notificationsSettingsTitle: String
    val notificationsSettingsSubtitle: String
    val advancedSettingsTitle: String
    val advancedSettingsSubtitle: String
    val aboutTitle: String
    val aboutSubtitle: String
    val coreVersionsLabel: String
    val themeSection: String
    val startupSection: String
    val alwaysRunAsAdminTitle: String
    val alwaysRunAsAdminSubtitle: String
    val alwaysRunAsAdminActiveSubtitle: String
    val alwaysRunAsAdminDeclined: String
    val homeButtonsSection: String
    val homeListSection: String
    val homeSubscriptionsSection: String
    val listViewTitle: String
    val listViewSubtitle: String
    val deletionSection: String
    val pingSettingsTitle: String
    val pingSpeedSection: String
    val menuCleanupSection: String
    val settingsSectionApp: String
    val settingsSectionMore: String
    val notificationVpnSection: String
    val advancedConfigsSection: String
    val helpSection: String
    val deviceSection: String
    val addTitle: String
    val addLinkLabel: String
    val addPaste: String
    val addLinkHint: String
    val addButton: String
    val addFromQr: String
    val addFromFile: String
    val addNoSubscriptionSection: String
    val addFreeServersSubtitle: String
    val addManualTitle: String
    val addManualSubtitle: String
    val addDetectedJson: String
    val freeServersHowMany: String
    val freeServersSourceSection: String
    val freeServersFind: String
    val manualIntro: String
    val manualViaServices: String
    val manualOwnServer: String
    val manualLinkNote: String
    val engineStealthName: String
    val engineStealthDesc: String
    val engineChainName: String
    val engineChainDesc: String
    val engineVkTurnDesc: String
    val engineOpenFluxDesc: String
    val engineWireguardDesc: String
    val engineSnolcDesc: String
    val engineMasterDnsDesc: String
    val engineStandardName: String
    val engineStandardDesc: String
    val engineGroupProxy: String
    val engineTypeTitle: String
    val howToConnectSection: String
    val extraProtectionSection: String
    val warpSubtitle: String
    val autoInstallTitle: String
    val autoInstallText: String
    val autoInstallButton: String
    val autoInstallOrManual: String
    val deleteLocationButton: String
    val subscriptionActionRefresh: String
    val subscriptionActionShare: String
    val subscriptionActionPanel: String
    val subscriptionForAllServers: String
    fun addDetectedMany(n: Int): String
    fun addDetectedSubscription(host: String): String
    fun addDetectedKey(proto: String): String
    fun addDetectedConfig(kind: String): String
    fun subscriptionExpiresIn(date: String, days: Long): String
    fun subscriptionServersCount(total: Int, alive: Int?): String
}

object RuStrings : Strings {
    override val languageName = "Русский"
    override val navConnection = "Подключение"
    override val navSettings = "Настройки"
    override val connectionTime = "Время подключения"
    override val refreshSubscriptions = "Обновить подписки"
    override val configurations = "КОНФИГУРАЦИИ"
    override val labelSetup = "НАСТРОИТЬ"
    override val labelStop = "СТОП"
    override val labelStart = "СТАРТ"
    override val addCustomLocation = "Добавить локацию"
    override val addSubscription = "Добавить подписку"
    override val groupPinToTop = "Закрепить наверху"
    override val groupUnpinFromTop = "Открепить"
    override val groupSortByPing = "Сортировать по пингу"
    override val groupAutoUpdate = "Автообновление"
    override val refreshThisSubscription = "Обновить подписку"
    override val renameSubscription = "Переименовать"
    override val renameSubscriptionHint = "Пустое название вернёт исходное"
    override val subscriptionLink = "Ссылка подписки"
    override val subscriptionLinkHint = "Новая ссылка (http/https). Серверы, названия и настройки сохранятся, подписка сразу обновится по ней."
    override val subscriptionLinkReadOnlyHint = "Ссылку этой подписки нельзя изменить"
    override val subscriptionLinkRejected = "Ссылка не принята: нужен адрес http/https, не совпадающий с адресом другой подписки"
    override val subscriptionCascadeTitle = "Каскад для всей подписки"
    override val subscriptionCascadeHint = "Ссылка прокси (vless://, vmess://, trojan://, ss://). Впишется вторым прокси во все серверы подписки и сохранится при обновлении. Пусто — убрать"
    override val subscriptionCascadeApply = "Применить ко всем"
    override val subscriptionCascadeRemove = "Убрать каскад"
    override val subscriptionCascadeRejected = "Каскад не принят: нужна рабочая ссылка прокси (vless://, vmess://, trojan://, ss://)"
    override val subscriptionCopyJson = "Скопировать JSON подписки"
    override val subscriptionJsonCopied = "JSON скопирован ✓"
    override val subscriptionJsonEmpty = "Нечего копировать: серверы подписки нельзя выразить в JSON"
    override val exitApp = "Выход"
    override val simpleModeShort = "Простой"
    override val simpleModeTunnel = "Туннель"
    override val simpleModeProxy = "Прокси"
    override val simpleModeRuNoAds = "РФ без рекламы"
    override val simpleModeRuWithAds = "РФ с рекламой"
    override val simpleModeServersTitle = "Серверы"
    override val freeServersAvailableFmt = "Доступно рабочих серверов: %d"
    override val reorderDone = "Готово"
    override val reorderButton = "Порядок"
    override val zapretTitle = "Zapret (обход DPI)"
    override val zapretSubtitleExists = "Локация уже создана (доступна только 1 локация)"
    override val zapretSubtitleFree = "Бесплатный локальный обход DPI без сервера (1 локация)"
    override val zapretSubtitleFreeShort = "Бесплатный локальный обход DPI без сервера"
    override val zapretCreatedSnackbar = "Создана локация Zapret (DPI)"
    override val ownVlessDesc = "Свой VLESS-сервер: вставьте ссылку или заполните поля вручную"
    override val ownHysteria2Desc = "Свой Hysteria 2 сервер (QUIC): вставьте ссылку или заполните поля вручную"
    override val ownSstpDesc = "Свой SSTP-сервер: вставьте ссылку или заполните поля вручную"
    override val ownNaiveDesc = "Свой Naïve-сервер (HTTPS/QUIC): вставьте ссылку или заполните поля вручную"
    override val panelSectionTitle = "Панель YPtun"
    override val panelInstallTitle = "Установить панель YPtun"
    override val panelInstallSubtitle = "Развернуть веб-панель управления серверами и нодами на своём VPS"
    override val lockedVkAutoCallHint = "Если выполнен вход в VK, звонок создастся автоматически (поле можно оставить пустым)."
    override val lockedVkTeamsOptionalHint = "Необязательно для VK Teams (оставьте пустым или укажите ссылку для резервного режима)."
    override val lockedVkAutoCreateLabel = "Автосоздание звонка VK (при авторизации)"
    override val lockedVkAuthModeTitle = "Режим авторизации VK (qWDTT)"
    override val lockedAuthAuto = "Авто"
    override val lockedAuthAccount = "Аккаунт VK"
    override val lockedAuthAnonymous = "Анонимно"
    override val lockedRawModeLabel = "Raw-режим (SOCKS5 без WireGuard)"
    override val lockedVideoObfsLabel = "Видео-обфускация (по умолчанию аудио)"
    override val lockedTurnTcpLabel = "TURN через TCP (вместо UDP)"
    override val lockedAutoCaptchaLabel = "Авто-решение капчи VK"
    override val lockedTurnStreamsLabel = "Потоки TURN (0 = авто)"
    override val serverRestart = "Перезагрузить"
    override val serverUninstallVps = "Удалить с VPS"
    override val serverClose = "Закрыть"
    override val serverCancel = "Отмена"
    override val newYearThemeTitle = "Новогодняя тема"
    override val newYearThemeOn = "Включена (26 дек — 14 янв)"
    override val newYearThemeOff = "Выключена"
    override val ofInstallTitle = "Автоустановка выходной ноды OpenFlux"
    override val ofInstallDescFmt = "Подключусь к VPS по SSH, загружу OpenFlux и запущу выходную ноду службой systemd (%s)."
    override val ofVpsHostLabel = "IP/хост VPS"
    override val ofSshLoginLabel = "Логин SSH"
    override val ofSshPortLabel = "Порт"
    override val ofDirectPortSuffix = "порт VPS"
    override val ofCupsRoomsSuffix = "комнаты (пусто = создать)"
    override val ofLinksSuffix = "ссылки (по одной в строке)"
    override val ofSecretAutoHint = "Ключ шифрования (AES-256-GCM) сгенерируется автоматически и подставится в локацию."
    override val ofMaxTokenLabel = "Токен MAX выходной ноды"
    override val ofMaxTokenHint = "Отдельный аккаунт, которому звонит клиент. Хранится только на VPS."
    override val ofMailruLinksLabel = "Ссылки Mail.ru (одна или несколько)"
    override val ofCupsRoomsLabel = "Комнаты cups.online (пусто = создать на VPS)"
    override val ofTelemostLinksLabel = "Ссылки Телемоста (одна или несколько)"
    override val ofYandexDocLinksLabel = "Ссылки на Яндекс Документ (одна или несколько)"
    override val ofCupsPlaceholder = "Оставьте пустым для автосоздания\nили вставьте готовый список / ссылки"
    override val ofCupsSupportHint = "Оставьте поле пустым — нода сама создаст выбранное число комнат на interview.cups.online и подставит их в локацию."
    override val ofMultiLinksSupportHint = "Можно указать несколько ссылок по одной в строке — нода и клиент объединят их в мультикомнаты для скорости."
    override val ofCupsCountTitle = "Количество комнат cups.online (мультикомнаты)"
    override val ofCupsCustomCountFmt = "Своё число комнат (%s)"
    override val ofNodeModeTitle = "Режим работы ноды"
    override val ofNodeModeL3 = "L3 (быстрый, x3 скорость)"
    override val ofNodeModeL4 = "L4 (совместимый)"
    override val ofNodeModeL3Hint = "Пакетный режим L3 (CAP_NET_RAW + правило RST только для IP ноды) значительно быстрее L4 — рекомендуется для мультитранспорта."
    override val ofNodeModeL4Hint = "Потоковый режим L4 (gVisor) работает без iptables/raw-сокетов, но ограничивает пропускную способность."
    override val ofInstallError = "Ошибка установки"
    override val ofDone = "Готово"
    override val ofRunning = "Выполняется…"
    override val ofInstallOrUpdate = "Установить / Обновить"
    override val edManualSetupFmt = "%s — ручная настройка"
    override val edServerAddress = "Адрес сервера"
    override val edPort = "Порт"
    override val edUsername = "Имя пользователя (логин)"
    override val edPassword = "Пароль"
    override val edPasswordAuth = "Пароль (auth)"
    override val edSniDefaultHost = "По умолчанию совпадает с адресом"
    override val edAlpnComma = "ALPN (через запятую)"
    override val edPortHopping = "Порт-хоппинг (mport / ports)"
    override val edPortHoppingPlaceholder = "например: 443,5000-6000"
    override val edObfsType = "Тип обфускации (obfs)"
    override val edObfsPlaceholder = "salamander, gecko или оставьте пустым"
    override val edObfsPassword = "Пароль обфускации"
    override val edMinPacketSize = "Мин. размер пакета (minPacketSize)"
    override val edMaxPacketSize = "Макс. размер пакета (maxPacketSize)"
    override val edUpMbps = "Скорость отдачи (Upload, Mbps)"
    override val edDownMbps = "Скорость загрузки (Download, Mbps)"
    override val edAutoZero = "0 = авто"
    override val edAllowInsecureTitle = "Разрешить небезопасный TLS"
    override val edAllowInsecureSubtitle = "allowInsecure — не проверять сертификат сервера"
    override val edTransport = "Транспорт"
    override val edSecurity = "Безопасность"
    override val edNaiveQuicSubtitle = "naive+quic:// вместо naive+https://"
    override val olcInstallTitle = "Установка olcRTC на VPS"
    override val olcInstallDescFmt = "Подключусь к VPS по SSH и подниму по процессу olcRTC на каждую комнату (%s). Ключ шифрования сгенерируется на сервере и подставится в локацию вместе с комнатами."
    override val olcServiceLabel = "Сервис"
    override val olcTransportLabel = "Транспорт"
    override val olcJitsiInstance = "Инстанс jitsi"
    override val olcRoomsLabelFmt = "Комнаты (по одной в строке, до %s)"
    override val olcServerDns = "DNS сервера"
    override val olcAppliedNote = "\nКомнаты и ключ подставлены в локацию."
    override val pnTitleFmt = "Панель YPtun (v%s)"
    override val pnDescFmt = "Разворачивает Docker-контейнер Панели YPtun на Debian/Ubuntu VPS. В самой панели в разделе «Серверные части» можно в 1 клик загрузить ядра с GitHub под версию клиента %s."
    override val pnInstalledFmt = "Панель установлена (ветка/тег: %s)."
    override val pnAdminUrlFmt = "Админка: %s"
    override val pnSshTunnelFmt = "SSH-туннель (если без домена):\n%s"
    override val pnCopySsh = "Копировать SSH"
    override val pnOpenPanel = "Открыть панель"
    override val pnVpsHostLabel = "IP или домен VPS"
    override val pnPanelPort = "Порт панели"
    override val pnPanelDomainOpt = "Домен / URL (опц.)"
    override val pnAccessTitle = "Доступ к панели:"
    override val pnAccessPublic = "По IP / домену (0.0.0.0)"
    override val pnAdminUser = "Логин админа"
    override val pnAdminPass = "Пароль админа"
    override val pnInstallBtn = "Установить панель"
    override val pnInstallingBtn = "Установка…"
    override val pnInstallError = "Ошибка установки панели"
    override val mdnsLbAuto = "Адаптивная"
    override val mdnsLbLowestLatency = "Мин. задержка"
    override val mdnsLbRoundRobin = "По кругу"
    override val mdnsLbWeighted = "По весу"
    override val mdnsResolversTitle = "DNS-резолверы"
    override val mdnsModeAuto = "Авто (Smart Pool)"
    override val mdnsModeCustom = "Свои / DoT / DoH"
    override val mdnsResolversFieldLabel = "DNS-резолверы (UDP / TCP / DoT / DoH)"
    override val mdnsResolversFieldHint = "Через запятую или с новой строки. Поддерживаются IP, CIDR (192.168.1.0/30), tcp://, dot://, https:// и auto."
    override val mdnsSmartPoolTitle = "Smart Pool поверх списка"
    override val mdnsSmartPoolReqHint = "Включён автоматически: нужен для DoT / DoH / TCP и «auto»."
    override val mdnsSmartPoolOptHint = "Проверяет прохождение туннеля и защищает от rate-limit (выключите для прямого IP вашего VPS)."
    override val mdnsAutoActiveTitle = "Автоподбор резолверов активен (auto)"
    override val mdnsAutoActiveDescFmt = "Smart Pool подбирает до %s рабочих DNS из встроенного каталога (~5000+ серверов), проверяет каждый реальным запросом к туннелю и запоминает самые быстрые."
    override val mdnsAutoActiveNote = "Важно: для «auto» у домена туннеля в DNS должна быть NS-запись на ваш VPS. Если сервер работает в прямом режиме по IP без NS-делегирования, переключитесь на «Свои / DoT / DoH» и выключите Smart Pool."
    override val mdnsLbTitle = "Балансировка Smart Pool"
    override val mdnsPoolSizeTitle = "Максимум активных резолверов в пуле"
    override val mdnsCountryLabel = "Приоритетная страна (ISO, необязательно)"
    override val mdnsCountryPlaceholder = "RU, DE, NL — или пусто для всех"
    override val vkAccountTitle = "Аккаунт VK"
    override val vkAccountSubtitle = "Авторизация VK для freeturn, qWDTT и Turnable"
    override val addPasteSubtitle = "Ссылки, Xray/sing-box JSON, AmneziaWG и OpenVPN .ovpn"
    override val visitSubscriptionPage = "Посетить страницу подписки"
    override val sshAuthUseKey = "Вход по SSH-ключу"
    override val sshPasswordLabel = "Пароль SSH"
    override val sshKeyLabel = "Приватный SSH-ключ"
    override val sshKeyPassphraseLabel = "Пароль ключа (если есть)"
    override val sshKeyLoadFromFile = "Загрузить из файла"
    override val telegramProxyTitle = "Прокси Telegram"
    override val telegramProxySubtitle = "Фоновый SOCKS5 для Telegram. При первом включении нужен интернет — затем пропишите адрес в настройках прокси Telegram (или нажмите «Открыть Telegram»)."
    override val telegramProxyNotifActive = "Прокси Telegram активен"
    override val telegramProxyRegionNote = "⚠️ Работает не во всех регионах (преимущественно в России) и не у всех провайдеров."
    override val telegramProxyGenerating = "Генерация конфигурации… (нужен интернет)"
    override val telegramProxyRunning = "Активен"
    override val telegramProxyError = "Ошибка"
    override val telegramProxyLogin = "Логин"
    override val telegramProxyPassword = "Пароль"
    override val telegramProxyCopyLink = "Копировать"
    override val telegramProxyLinkCopied = "Ссылка скопирована"
    override val telegramProxyOpen = "Открыть"
    override val groupDelete = "Удалить подписку"
    override val delete = "Удалить"
    override val cancel = "Отмена"
    override fun selectedCount(count: Int) = "Выбрано: $count"
    override val deleteSubscriptionTitle = "Удалить подписку?"
    override fun deleteSubscriptionMessage(count: Int) =
        "Будут удалены все конфигурации этой подписки ($count)."
    override val deleteAllSubscriptionsTitle = "Удалить все подписки?"
    override val deleteAllSubscriptionsMessage =
        "Будут удалены все конфигурации из подписок. Собственные локации сохранятся."
    override val deleteAllConfigsTitle = "Удалить все конфигурации?"
    override val deleteLocationTitle = "Удалить конфигурацию?"
    override val deleteLocationMessage = "Эта локация будет удалена. Действие необратимо."
    override val deleteAllConfigsMessage =
        "Будут удалены все конфигурации и подписки. Это действие необратимо."
    override val menuDeleteAllSubscriptions = "Удалить все подписки"
    override val menuDeleteAllConfigs = "Удалить все конфигурации"
    override val menuAutoConnect = "Авто (быстрейший)"
    override val autoButtonLabel = "Авто"
    override val autoConnectSearching = "Поиск быстрейшего сервера…"
    override val autoConnectNoServers = "Нет готовых серверов"
    override val autoConnectFailed = "Не удалось подключиться ни к одному серверу"
    override fun autoConnectConnected(name: String) = "Подключено: $name"
    override val menuDeleteUnreachable = "Удалить недоступные"
    override val menuDeleteDuplicates = "Удалить дубликаты"
    override val createFolder = "Создать группу"
    override val folderEmpty = "Группа пуста — добавьте локации через долгое нажатие"
    override val folderRename = "Переименовать"
    override val folderDelete = "Удалить группу"
    override val folderDeleteTitle = "Удалить группу?"
    override val folderDeleteMessage = "Группа будет удалена. Локации и подписки из неё не удаляются — они вернутся в общий список."
    override val newFolderTitle = "Новая группа"
    override val folderNameHint = "Название группы"
    override val moveToFolder = "В группу"
    override val removeFromFolder = "Убрать из групп"
    override val chooseFolderTitle = "Выберите группу"
    override val newFolderOption = "Новая группа…"
    override val folderCreate = "Создать"
    override val folderSave = "Сохранить"
    override val deleteUnreachableTitle = "Удалить недоступные?"
    override val deleteUnreachableMessage =
        "Будут удалены собственные локации, которые при последнем пинге оказались недоступны. Подписки не затрагиваются."
    override val deleteDuplicatesTitle = "Удалить дубликаты?"
    override val deleteDuplicatesMessage =
        "Будут удалены повторяющиеся собственные локации с одинаковой конфигурацией (останется по одной). Подписки не затрагиваются."
    override fun unreachableDeleted(count: Int) = "Удалено недоступных: $count"
    override fun duplicatesDeleted(count: Int) = "Удалено дубликатов: $count"
    override val noUnreachableFound = "Недоступные локации не найдены"
    override val noDuplicatesFound = "Дубликаты не найдены"
    override val settings = "Настройки"
    override val dynamicTheme = "Динамическая тема"
    override val dynamicThemeOn = "Системные цвета Android"
    override val dynamicThemeOff = "Цвета YPtun"
    override val lightTheme = "Светлая тема"
    override val lightThemeOn = "Белый фон, тёмная тема системы игнорируется"
    override val lightThemeOff = "Тёмный фон"
    override val coloredPingTitle = "Цветной пинг"
    override val coloredPingOn = "Зелёный (<150мс), жёлтый (<300мс), оранжевый (≥300мс)"
    override val coloredPingOff = "Всегда зелёный"
    override val animatedGlowTitle = "Анимация волн у кнопки"
    override val animatedGlowOn = "Плавные микроволны свечения при подключении"
    override val animatedGlowOff = "Статичное свечение"
    override val routing = "Маршрутизация"
    override val routingSubtitle = "Обход LAN/России, блокировка рекламы, домены"
    override val trafficSettings = "Настройки трафика"
    override val trafficSettingsSubtitle = "DNS, мультиплексирование, стратегия доменов"
    override val connectionSettings = "Настройки подключения"
    override val connectionSettingsSubtitle = "Режим, SOCKS5-прокси, маршрутизация приложений"
    override val subscriptionsSharing = "Подписки и обмен"
    override val updates = "Обновления"
    override val applicationSettings = "Настройки приложения"
    override val applicationSettingsSubtitle = "Автоподключение, подтверждение удаления"
    override val urlSchemes = "Схемы URL"
    override val urlSchemesSubtitle = "Deep-link импорт и управление"
    override val logs = "Журнал"
    override val logsSubtitle = "Диагностика и экспорт"
    override val info = "ИНФОРМАЦИЯ"
    override fun version(v: String) = "Версия: $v"
    override fun xrayVersion(v: String) = "Xray: $v"
    override fun singboxVersion(v: String) = "sing-box: $v"
    override fun vkturnVersion(v: String) = "VK-TURN (freeturn): $v"
    override fun wdttVersion(v: String) = "VK-TURN (WDTT): $v"
    override fun awgVersion(v: String) = "AmneziaWG: $v"
    override fun olcrtcVersion(v: String) = "OLCRTC: $v"
    override fun domainStrategyName(v: String) = when (v) {
        "prefer_ipv4" -> "Предпочитать IPv4"
        "prefer_ipv6" -> "Предпочитать IPv6"
        "ipv4_only" -> "Только IPv4"
        "ipv6_only" -> "Только IPv6"
        else -> v
    }
    override fun hwid(v: String) = "HWID: $v"
    override val community = "Сообщество"
    override val termsOfUse = "Условия использования"
    override val howToConnect = "Как подключиться?"
    override val featuresGuideTitle = "Информация о функциях приложения"
    override val featuresGuideSubtitle = "Описание всех настроек и протоколов на GitHub"
    override val donate = "Поддержать проект"
    override val donateSubtitle = "USDT · TON · GRAM — нажмите, чтобы скопировать адрес"
    override val donateAddressCopied = "Адрес кошелька скопирован"
    override val supportProjectThanks = "Проект живёт на вашей поддержке — спасибо!"
    override val supportCrypto = "Криптовалюта"
    override val supportDonationAlertsHint = "Карты РФ, СБП · для России"
    override val supportVpnSub = "VPN-подписка от разработчика"
    override val supportVpnSubHint = "Купите VPN у автора и поддержите проект · Telegram @quofortpostbot"
    override val supportGithubStar = "Поставить звезду на GitHub"
    override val supportGithubStarHint = "Бесплатный способ помочь проекту"
    override val autoConnectTitle = "Автоподключение при запуске"
    override val autoConnectSubtitle = "Подключаться к выбранному конфигу при открытии приложения"
    override val showAutoButtonTitle = "Кнопка «Авто» на главном"
    override val showAutoButtonSubtitle = "Круглая кнопка рядом с кнопкой подключения — пингует все серверы и подключает к самому быстрому"
    override val showGroupAutoPickTitle = "Кнопка быстрого сервера у подписок и групп"
    override val showGroupAutoPickSubtitle = "Значок у подписки, папки и «Своих серверов» — пингует их серверы и подключает к самому быстрому"
    override val energySaverTitle = "Режим энергоэффективности"
    override val energySaverSubtitle = "Меньше расход батареи: реже проверки соединения, без журнала. Может замедлить авто-восстановление; применяется при следующем подключении"
    override val batteryOptTitle = "Отключить оптимизацию батареи"
    override val batteryOptSubtitle = "Чтобы VPN не отваливался в фоне за часы простоя. Открывает системные настройки"
    override val batteryOptDone = "Оптимизация батареи уже отключена ✓"
    override val confirmDeleteTitle = "Подтверждение удаления"
    override val confirmDeleteSubtitle = "Запрашивать подтверждение перед удалением подписок и конфигураций"
    override val allowConfigEditingTitle = "Разрешить редактирование конфигураций"
    override val allowConfigEditingSubtitle = "В редакторе локации появятся все параметры конфигурации для тонкой настройки (AmneziaWG: Jc, Jmin, Jmax, S1–S4, H1–H4, I1–I5 и другие). Неверное значение ломает туннель"
    override val shareUniversalLinkTitle = "Универсальная ссылка при «Поделиться»"
    override val shareUniversalLinkSubtitle = "Включено: ссылка yptun:// со всей локацией (движок, прокси, настройки). Выключено: ссылка конкретного протокола (vless://, freeturn:// и т. п.); у OpenFlux, Snolc и MasterDNS своей ссылки нет — отдаётся yptun://"
    override val awgTuningTitle = "AmneziaWG: тонкая настройка"
    override val awgTuningHint = "Значения должны совпадать с сервером. Пустое поле — параметр не задан. Каждое изменение применяется при сохранении локации"
    override val wgProtocolTitle = "Протокол"
    override val wgLoadFile = "Загрузить файл конфигурации AWG/WG"
    override val wgLoaded = "Конфигурация загружена"
    override val wgReplaceFile = "Заменить файл конфигурации"
    override val wgMissingPrefix = "Не хватает: "
    override val wgConnectionTitle = "Параметры подключения (ключи, адреса, пир)"
    override val language = "Язык"
    override val dns = "DNS"
    override val remoteDnsLabel = "Удалённый DNS (через прокси)"
    override val remoteDns2Label = "Второй удалённый DNS (необязательно)"
    override val directDnsLabel = "Прямой DNS (bootstrap)"
    override val dnsFormatsHint = "Можно обычный IP или DoH/DoT/DoQ: https://dns.google/dns-query, tls://1.1.1.1, quic://dns.adguard-dns.com"
    override val domainStrategy = "Доменная стратегия"
    override val multiplexing = "Мультиплексирование"
    override val useMux = "Использовать Mux"
    override val useMuxSubtitle = "Быстрее, но может снизить стабильность соединения"
    override val muxMaxConnections = "Макс. соединений (1–64)"
    override val fragmentation = "Фрагментирование (Xray)"
    override val useFragment = "Включить фрагментирование"
    override val useFragmentSubtitle = "Дробит TLS-пакеты для обхода DPI. Работает на ядре Xray."
    override val fragmentPackets = "Пакеты (tlshello или 1-3)"
    override val fragmentLength = "Длина (напр. 50-100)"
    override val fragmentInterval = "Интервал, мс (напр. 10-20)"
    override val mtuLabel = "MTU (1280–9000)"
    override val blockRuDomains = "Блокировать РФ-домены"
    override val blockRuDomainsSubtitle = "Встроенный список доменов РФ → 0.0.0.0. Работает на ядре Xray."
    override val fakeDnsTitle = "FakeDNS"
    override val fakeDnsSubtitle = "Подменяет ответы DNS фейковыми IP — приложения не видят реальные адреса, домен резолвится за прокси. Конфиг подписки со своим fakedns используется как есть."
    override val saveAndApply = "Сохранить и применить"
    override val routingTitle = "Маршрутизация и правила"
    override val bypassLan = "Обход LAN"
    override val bypassLanSubtitle = "Локальные/приватные адреса идут напрямую"
    override val showSystemApps = "Системные приложения"
    override val bypassRussia = "Обход России"
    override val bypassRussiaSubtitle = "RU-сайты и IP идут напрямую (geoip + geosite)"
    override val bypassChina = "Обход Китая"
    override val bypassChinaSubtitle = "CN-сайты и IP идут напрямую (AliDNS + geoip + geosite)"
    override val blockAds = "Блокировка рекламы"
    override val blockAdsSubtitle = "Блокировать рекламные и трекинговые домены"
    override val directDomains = "Прямые домены"
    override val blockedDomains = "Заблокированные домены"
    override val domainsPlaceholder = "example.com, по одному на строку"
    override val presets = "Пресеты"
    override val presetRuDirect = "Россия напрямую"
    override val presetCnDirect = "Китай напрямую"
    override val presetIrDirect = "Иран напрямую"
    override val presetAdsBlock = "Блок рекламы"
    override val presetRuAds = "Россия + без рекламы"
    override val presetAllVpn = "Всё через VPN"
    override val presetReset = "Сбросить"
    override val sbRoutingAdvanced = "Маршрутизация sing-box (продвинутое)"
    override val sbRoutingAdvancedDesc =
        "Дословный JSON sing-box. Выполняется до переключателей выше. " +
            "Пример правил: [{\"domain_suffix\":[\"openai.com\"],\"outbound\":\"direct\"}]"
    override val sbRouteRulesLabel = "route.rules (JSON-массив)"
    override val routingTabSimple = "Простой"
    override val routingTabRules = "Правила"
    override val routingTabHapp = "Профили"
    override val routingShareAllButton = "Импорт / экспорт всех настроек"
    override val routingShareAllTitle = "Настройки маршрутизации"
    override val routingShareAllDesc = "Скопируйте все профили одной ссылкой yptun://routing или вставьте её, чтобы импортировать."
    override val routingExportCopy = "Скопировать ссылку"
    override val routingImportPaste = "Вставьте yptun://routing"
    override val routingImportApply = "Импортировать"
    override val routingImportInvalid = "Неверная ссылка"
    override val routingRulesTitle = "Правила маршрутизации"
    override val routingRulesDesc = "Свой список правил в стиле v2rayNG. Работает на движке sing-box; правила применяются по порядку сверху вниз."
    override val routingRulesEmpty = "Правил пока нет. Добавьте первое."
    override val routingRuleAdd = "Добавить правило"
    override val routingRuleEdit = "Правило"
    override val routingRuleDelete = "Удалить правило"
    override val routingRuleName = "Название маршрута"
    override val routingRuleOutbound = "Исходящий"
    override val routingRuleDomains = "Домены"
    override val routingRuleIps = "IP / geoip"
    override val routingRuleSource = "Источник (IP)"
    override val routingRulePort = "Порт"
    override val routingRuleSourcePort = "Порт источника"
    override val routingRuleNetwork = "Сеть"
    override val routingRuleNetworkType = "Тип сети"
    override val netTypeWifi = "Wi-Fi"
    override val netTypeCellular = "Сотовая"
    override val netTypeEthernet = "Ethernet"
    override val netTypeOther = "Другое"
    override val routingRuleProtocol = "Протокол"
    override val routingRuleClient = "Клиент (TLS)"
    override val routingRuleMetered = "Платная сеть"
    override val routingRuleClashMode = "Режим Clash"
    override val routingRuleApps = "Приложения (пакеты)"
    override val routingRulePackageRegex = "Регулярное выражение пакетов"
    override val routingRuleEnabled = "Включено"
    override val routingRuleNetworkAny = "Любая"
    override val routingOutProxy = "Через прокси"
    override val routingOutDirect = "Напрямую"
    override val routingOutBlock = "Блокировать"
    override val routingRuleAction = "Действие маршрутизации"
    override val routingActionRoute = "Маршрут"
    override val routingActionRouteOptions = "Опции маршрута"
    override val routingActionSniff = "Сниффинг"
    override val routingActionResolve = "Резолвинг"
    override val routingActionHijackDns = "Перехват DNS"
    override val routingActionReject = "Отклонить"
    override val sbRuleSetLabel = "rule_set (JSON-массив)"
    override val sbInvalidJsonArray = "Некорректный JSON-массив"
    override val routingProfiles = "Профили маршрутизации"
    override val routingProfilesSubtitle = "Happ-совместимые правила — глобально или для отдельной локации"
    override val routingProfileGlobal = "Глобальный профиль"
    override val routingProfileNone = "Без профиля"
    override val routingProfileGlobalHint = "Применяется ко всем подключениям, если у локации не задан свой профиль"
    override val routingProfileAdd = "Создать профиль"
    override val routingPresets = "Готовые пресеты"
    override val routingPresetChina = "Китай напрямую"
    override val routingPresetChinaDesc = "Сайты и IP Китая — напрямую, всё остальное через прокси"
    override val routingPresetIran = "Иран напрямую"
    override val routingPresetIranDesc = "Сайты и IP Ирана — напрямую, всё остальное через прокси"
    override val routingProfileDnsHint = "DNS профиля (пусто — как в настройках трафика)"
    override val routingProfileImportLink = "Импорт по ссылке happ://"
    override val routingProfilePasteHint = "happ://routing/add/…"
    override val routingProfileNewName = "Новый профиль"
    override val routingProfileName = "Название"
    override val routingProfileDelete = "Удалить профиль"
    override val routingProfileShare = "Поделиться ссылкой happ://"
    override val routingProfileGlobalProxy = "Весь трафик через прокси"
    override val routingProfileGlobalProxyDesc = "Иначе — напрямую, кроме списков «через прокси»"
    override val routingProfileRouteOrder = "Порядок правил"
    override val routingProfileDomainStrategy = "Стратегия доменов"
    override val routingExpert = "Экспертные настройки"
    override val routingExpertDesc = "Тонкая настройка маршрутизации отдельно для Xray и sing-box"
    override val routingExpertInherit = "По умолчанию"
    override val routingExpertSniffing = "Анализ домена (sniffing)"
    override val routingExpertSniffingDesc = "Нужен, чтобы правила domain:/geosite: срабатывали по SNI/Host. Без него .ru-правила не действуют."
    override val routingExpertRouteOnly = "Только для маршрутизации (routeOnly)"
    override val routingExpertRouteOnlyDesc = "Определять домен только для правил, но соединяться по исходному адресу."
    override val routingExpertResolve = "Резолвить домен (resolve)"
    override val routingExpertResolveDesc = "Преобразовывать домен в IP, чтобы срабатывали geoip:/ip-правила."
    override val routingProxySites = "Через прокси: сайты"
    override val routingProxyIp = "Через прокси: IP"
    override val routingDirectSites = "Напрямую: сайты"
    override val routingDirectIp = "Напрямую: IP"
    override val routingBlockSites = "Блокировать: сайты"
    override val routingBlockIp = "Блокировать: IP"
    override val routingSelectorsHint = "geosite:ru, domain:vk.com — по одному на строку"
    override val routingIpSelectorsHint = "geoip:ru, asn:62041, 10.0.0.0/8 — по одному на строку"
    override val routingGeoDatabases = "Геобазы (geoip.dat / geosite.dat)"
    override val routingGeoDatabasesDesc = "Нужны для селекторов geoip:/geosite: на ядре Xray. Загружаются из указанных ниже источников."
    override val routingGeoUpdate = "Обновить геобазы"
    override val routingGeoUpdating = "Загрузка…"
    override val routingGeoNever = "Не загружены"
    override val routingGeoipUrl = "URL geoip.dat"
    override val routingGeositeUrl = "URL geosite.dat"
    override val routingProfileSaved = "Профиль сохранён"
    override val routingProfileImported = "Профиль маршрутизации импортирован"
    override val routingProfileInvalidLink = "Неверная ссылка маршрутизации"
    override val routingProfileEmpty = "Профилей пока нет"
    override fun routingGeoUpdated(ts: String) = "Обновлено: $ts"
    override fun routingProfileRuleCount(n: Int) = "правил: $n"
    override val locationRoutingProfile = "Маршрутизация"
    override val locationRoutingGlobalDefault = "Глобальный"
    override val urlSchemeAddConfig = "ДОБАВИТЬ КОНФИГ"
    override val urlSchemeAddSubscription = "ДОБАВИТЬ ПОДПИСКУ"
    override val urlSchemeControl = "УПРАВЛЕНИЕ"
    override val copy = "Копировать"
    override val addConnection = "Добавить подключение"
    override val addConnectionSubtitle = "Подписка или своя локация"
    override val scanQr = "Сканировать QR-код"
    override val scanQrSubtitle = "Подписка или olcrtc URI"
    override val pasteLink = "Вставить ссылку или URI"
    override val pasteLinkSubtitle = "Подписка, olcrtc или конфигурация sing-box"
    override val importFile = "Импорт из файла"
    override val importFileSubtitle = "Подписка, olcrtc или конфигурация sing-box"
    override val freeServers = "Бесплатные серверы"
    override val freeServersSubtitle = "Публичные списки серверов — скачать и отсеять нерабочие"
    override val freeServersLoading = "Загрузка и проверка бесплатных серверов…"
    override val freeServersWaitNotice = "Поиск и проверка серверов может занять некоторое время, пожалуйста, подождите…"
    override val selectAll = "Выбрать все"
    override val deselectAll = "Снять все"
    override val freeServersDisclaimer = "Публичные серверы быстро устаревают. Рекомендуется периодически очищать старые и добавлять новые."
    override val freeServersSourceNotice = "Серверы берутся из открытых списков на GitHub и не имеют отношения к разработчикам YPtun — мы их не создаём и не контролируем. Используйте на свой риск."
    override val freeServersWarpAll = "WARP на сервере для всех"
    override val freeServersWarpAllHint = "Рекомендуется для бесплатных серверов: трафик выходит в интернет через Cloudflare WARP, а не напрямую с чужого сервера (безопаснее). AmneziaWG для российских серверов, WireGuard для остальных. Облачком у сервера можно выключить."
    override fun addSelectedServers(count: Int) = "Добавить выбранные ($count)"
    override fun freeServersImported(working: Int, total: Int) = "Добавлено рабочих серверов: $working из $total"
    override fun freeServersProgressText(checked: Int, total: Int, found: Int) = "Проверено: $checked из $total (найдено: $found)"
    override val freeServersStopKeep = "Стоп и показать"
    override val pingPause = "Пауза"
    override val pingResume = "Продолжить"
    override val pingRestart = "Заново"
    override val pingPausedLabel = "на паузе"
    override fun pingProgress(done: Int, total: Int, alive: Int) = "Проверено: $done из $total · доступно: $alive"
    override fun etaLeft(sec: Int) = "осталось ~" + etaText(sec, "с", "мин", "ч")
    override val freeServersContinue = "Продолжить поиск"
    override fun freeServersContinueLeft(n: Int) = "Продолжить поиск · осталось $n"
    override val freeServersNothingYet = "Пока не найдено ни одного работающего сервера"
    override val updateSubscriptionsAction = "Обновить подписки"
    override val updateSubscriptionsSubtitle = "Обновить локации импортированных подписок"
    override val createCustomLocation = "Создать собственную локацию"
    override val createCustomLocationSubtitle = "Комната, ключ, провайдер и транспорт"
    override val connectionMode = "Режим подключения"
    override val socks5Proxy = "SOCKS5-прокси"
    override val securedSocksProxy = "Защищённый SOCKS-прокси"
    override val securedSocksProxySubtitle = "Логин и пароль на своём порту"
    override val securedSocksProxyOff = "Выключен · 127.0.0.1:8080 без авторизации"
    override val setSystemProxyTitle = "Системный прокси (режим Proxy)"
    override val setSystemProxyOn = "Прокси прописывается в систему — браузеры и приложения идут через него сами"
    override val setSystemProxyOff = "Система не затрагивается — укажите адрес прокси только в нужных приложениях"
    override val splitTunneling = "Раздельное туннелирование"
    override val routingBehavior = "Поведение маршрутизации"
    override val appsUsingYptun = "Приложения через YPtun"
    override val bypassedApps = "Приложения в обход"
    override val search = "Поиск"
    override val appListSection = "Список приложений"
    override val endpointSection = "Адрес"
    override val credentialsSection = "Учётные данные"
    override val applicationLogsTitle = "Журнал"
    override val updatesTitle = "Обновления"
    override fun currentVersion(v: String) = "Текущая версия $v"
    override val checkInterval = "Интервал проверки"
    override val copyFullConfig = "Скопировать конфигурацию"
    override val currentConfig = "Текущая конфигурация"
    override val subscriptionsSection = "Подписки"
    override val noSubscriptions = "Нет подписок"
    override val noSubscriptionsSubtitle = "Импортированные HTTPS-подписки появятся здесь."
    override val listenAddress = "Адрес прослушивания"
    override val listenAddressRequired = "Укажите адрес"
    override val savingRestarts = "Сохранение перезапустит активное подключение"
    override val unsavedChange = "Есть несохранённые изменения"
    override val port = "Порт"
    override val portRequired = "Укажите порт"
    override val username = "Имя пользователя"
    override val password = "Пароль"
    override val generatedPassword = "Сгенерированный пароль"
    override val passwordRequired = "Укажите пароль"
    override val usernameRequired = "Укажите имя пользователя"
    override val regeneratePassword = "Сгенерировать пароль"
    override val save = "Сохранить"
    override val share = "Поделиться"
    override val searchApps = "Поиск приложений"
    override val noApps = "Приложений нет"
    override val noMatchingApps = "Ничего не найдено"
    override val noAppsHint = "Установите приложения, чтобы настроить правила."
    override val noMatchHint = "Попробуйте другое имя или пакет."
    override val noAppListNeeded = "Список приложений не нужен"
    override val everyAppSameRoute = "Все приложения идут одним маршрутом TUN"
    override val lastCheck = "Последняя проверка"
    override val notCheckedYet = "Ещё не проверялось"
    override val checkNow = "Проверить сейчас"
    override val fullTunnel = "Полный туннель"
    override val localSocksProxy = "Локальный SOCKS5-прокси"
    override val systemVpnInterface = "Системный VPN-интерфейс"
    override val localSocksEndpoint = "Локальный SOCKS-эндпоинт"
    override val allApps = "Все приложения"
    override val selectedAppsOnly = "Только выбранные"
    override val bypassSelected = "Обход выбранных"
    override val everyAppUsesYptun = "Все приложения через YPtun"
    override val chooseAppsUseYptun = "Выберите приложения через YPtun"
    override val chooseAppsBypass = "Выберите приложения в обход YPtun"
    override fun appsCount(n: Int) = "$n ${ruPlural(n, "приложение", "приложения", "приложений")}"
    override fun useYptunCount(n: Int) = "${appsCount(n)} через YPtun"
    override fun onlyUseYptunCount(n: Int) = "Только ${appsCount(n)} через YPtun"
    override fun onlyCount(n: Int) = "Только ${appsCount(n)}"
    override fun bypassedCount(n: Int) = "${appsCount(n)} в обход"
    override fun bypassYptunCount(n: Int) = "${appsCount(n)} в обход YPtun"
    override val allAppsUseYptunStatus = "Все приложения через YPtun"
    override val noAppsSelectedStatus = "Приложения не выбраны"
    override val noAppsBypassStatus = "Нет приложений в обход YPtun"
    override val selectionRequired = "Требуется"
    override val noBypassedAppsValue = "Нет приложений в обход"
    override val savedForTunMode = "Сохранено для режима TUN"
    override val appliesWhenSettingsClose = "Применится при закрытии настроек"
    override val tunModeRoutingRule = "Правило маршрутизации режима TUN"
    override val bypassRuApps = "Обход RU-приложений"
    override val bypassRuOn = "Обход RU включён"
    override val ruBypassAccuracy = "Автоопределение может быть неточным."
    override val ruBypassNoMatches = "Нет подходящих установленных приложений"
    override fun ruBypassMatchedByPackage(n: Int) = "${appsCount(n)} по пакету"
    override val ruBypassNoneSelected = "RU-приложения не выбраны"
    override fun ruBypassAlreadySelected(n: Int) = "${appsCount(n)} уже выбрано"
    override fun ruBypassAutoBypassed(n: Int) = "${appsCount(n)} авто-обход"
    override fun ruBypassAutoManual(auto: Int, manual: Int) = "$auto авто · $manual вручную"
    override val releaseChannelLabel = "Релиз"
    override fun downloadingAsset(name: String) = "Загрузка $name…"
    override fun updateStage(step: Int, total: Int, title: String) = "Этап $step из $total: $title"
    override val updateStageDownloadPatch = "Загрузка патча"
    override val updateStageDownloadInstaller = "Загрузка установщика"
    override val updateStageApplyPatch = "Применение патча"
    override val updateStageInstall = "Установка и перезапуск"
    override val updateStageRestart = "Перезапуск"
    override fun downloadFailed(error: String) = "Ошибка загрузки: $error"
    override fun installingAsset(name: String) = "Установка $name"
    override fun hoursShort(n: Int) = if (n == 0) "Никогда" else "$n ч"
    override val themeColor = "Цвет темы"
    override val elementColor = "Цвет элементов"
    override val textColor = "Цвет текста"
    override val customColorRgb = "Произвольный цвет (RGB)"
    override val qrShare = "QR / поделиться"
    override val refresh = "Обновить"
    override val subscriptionWebPage = "Страница"
    override val subscriptionSupport = "Поддержка"
    override val experimental = "Экспериментальные"
    override val experimentalSubtitle = "Cookies Telemost и прочее"
    override val privacy = "Конфиденциальность"
    override val privacySubtitle = "Что приложение отправляет наружу"
    override val providerReportTitle = "Отчёт провайдеру подписки (ProviderID)"
    override val providerReportSubtitle = "Раз в сутки сообщать провайдеру, что подписка используется"
    override val providerReportDetails = "Если провайдер добавил к подписке заголовок providerid (так делают панели Remnawave и Happ), приложение раз в сутки отправляет запрос на check.happ-proxy.com/provider. В нём уходят: ID провайдера, идентификатор устройства (HWID), ID приложения, ОС и её версия, модель устройства и версия приложения. Подписки работают и без этого отчёта. Выключено — этот запрос не отправляется вообще. Обновляя подписку, приложение по-прежнему передаёт панели данные об устройстве: они нужны ей для лимита устройств."
    override val experimentalUnlocked = "Экспериментальные настройки разблокированы"
    override val legacyUi = "Старый интерфейс"
    override val legacyUiSubtitle = "Прежний вид настроек, главного экрана и экрана сервера"
    override val hideSshInstall = "Скрыть автоустановку по SSH"
    override val hideSshInstallSubtitle = "Убрать кнопки установки на VPS с экрана сервера"
    override val hideSessionButton = "Скрыть кнопку «Сессия»"
    override val hideSessionButtonSubtitle = "Убрать кнопку «Сессия» с главного экрана"
    override val sessionTitle = "Сессия"
    override val sessionSubtitleExit = "Информация о выходном соединении"
    override val sessionProvider = "Провайдер"
    override val sessionCountry = "Страна"
    override val sessionCity = "Город"
    override val sessionRegion = "Регион"
    override val sessionLatitude = "Широта"
    override val sessionLongitude = "Долгота"
    override val sessionNote = "Ваш IP-адрес — это уникальный идентификатор вашего подключения в Интернете, аналогичный обратному адресу в письме. Данные запрашиваются только при открытии этого окна."
    override val sessionFailed = "Не удалось получить данные. Проверьте подключение"
    override val sessionShowIngress = "Показать ещё (входное соединение)"
    override val sessionHideIngress = "Скрыть входное соединение"
    override val sessionIngressTitle = "Входное соединение"
    override val sessionIngressServer = "Сервер"
    override val sessionIngressPort = "Порт"
    override val sessionIngressProtocol = "Протокол"
    override val sessionIngressTransport = "Транспорт"
    override val sessionIngressWarp = "Режим WARP"
    override val sessionIngressNote = "Узел, к которому устройство подключается в первую очередь."
    override val speedTestTitle = "Тест скорости"
    override val speedTestSubtitle = "Проверка вашего подключения к Интернету"
    override val speedTestAgain = "Повторить тест"
    override val speedPing = "Пинг"
    override val speedDownload = "Загрузка"
    override val speedUpload = "Отдача"
    override val speedMbps = "Мбит/с"
    override val speedMs = "мс"
    override val speedTestFailed = "Тест не удался. Проверьте подключение"
    override val notifSpeed = "Скорость в уведомлении"
    override val notifSpeedSubtitle = "Показывать загрузку ↓ и отдачу ↑ в шторке"

    override val notifPingTitle = "Отображение пинга в уведомлении"

    override val notifPingSubtitle = "Включено: пинг отдельной строкой над скоростью. Выключено: после названия сервера"

    override val notifPingWord = "Пинг"

    override val notifPingSourceTitle = "Откуда брать пинг"

    override val notifPingSourceLast = "Последний (замеренный вручную)"

    override val notifPingSourceAuto = "Автоматически в туннеле"

    override val notifPingIntervalLabel = "Раз в сколько минут"
    override val speedOnHomeTitle = "Скорость на главном экране"
    override val speedOnHomeSubtitle = "Под выбранной конфигурацией показывать ↓ и ↑"
    override val roomsInNotifTitle = "Комнаты / серверы в уведомлении"
    override val roomsInNotifSubtitle = "Показывать «подключено/всего» комнат (olcRTC мультикомната) или серверов (VK-TURN мультисервер freeturn)"
    override val notifySubExpiryTitle = "Уведомлять об окончании подписки"
    override val notifySubExpirySubtitle = "Локальное уведомление за несколько дней до конца подписки."
    override val panelAnnouncementsTitle = "Уведомления от панели"
    override val panelAnnouncementsSubtitle = "Показывать системное уведомление, когда владелец панели присылает объявление."
    override val vpsAutoInstallTitle = "Автоустановка на VPS"
    override val vpsAutoInstallSubtitle = "Выполняет развёртывание движка на VPS."
    override val hideEndpointWhenDescriptionTitle = "Скрывать IP и протокол при описании"
    override val hideEndpointWhenDescriptionSubtitle = "Если у локации есть описание — показывать его вместо протокола и IP в точке подключения."
    override val twoColumnLayoutTitle = "Конфигурации в две колонки"
    override val twoColumnLayoutSubtitle = "Показывать список конфигураций на главном экране в виде сетки из двух колонок."
    override val showSubscriptionExpiryTitle = "Показывать срок подписки"
    override val showSubscriptionExpirySubtitle = "Под датой обновления выводить «до дд.мм.гггг»"
    override val showSubscriptionDescriptionTitle = "Показывать описание подписки"
    override val showSubscriptionDescriptionSubtitle = "Текст от панели (announce) под названием подписки"
    override val subscriptionDescriptionLinesTitle = "Строк описания подписки"
    override val subscriptionDescriptionLinesUnlimited = "Без ограничений"
    override val showSubscriptionIconsTitle = "Показывать иконки подписок"
    override val showSubscriptionIconsSubtitle = "Иконка от панели слева от названия подписки"
    override val subscriptionUserAgentLabel = "User-Agent подписки"
    override val subscriptionUserAgentSubtitle = "Что приложение называет себе в запросах к панели подписки. По умолчанию — два запроса: основной как YPtun (чистые имена и ссылки) и второй как Happ/1.0 (FakeDNS-конфиг сервера, а также запасной вариант, если панель отказала YPtun). «Happ» — один запрос как Happ/1.0. «YPtun» — один запрос как YPtun, под Happ приложение не представляется вовсе (FakeDNS от панели не придёт). «v2rayTun» — один запрос как v2raytun/<платформа>."
    override val uaModeBoth = "Happ + YPtun (по умолчанию)"
    override val uaModeHapp = "Happ"
    override val uaModeYptun = "YPtun"
    override val uaModeV2raytun = "v2rayTun"
    override val sendDeviceInfoTitle = "Отправлять данные устройства подпискам"
    override val sendDeviceInfoSubtitle = "HWID, ID приложения, ОС и модель устройства. Выключено — ничего из этого не отправляется, но подписка с лимитом устройств может не выдаться"
    override val globalEngineLabel = "Движок для VLESS (глобально)"
    override val globalEngineSubtitle = "Ядро для VLESS и похожих транспортов, когда в настройках сервера выбрано «Авто». Настройка сервера важнее этой. xhttp всегда использует Xray."
    override val globalEngineAuto = "Авто"
    override val telemostCookiesDescription =
        "Cookies авторизованного аккаунта Яндекса (заголовок Cookie, напр. " +
            "«Session_id=…; yandexuid=…») — для приватных конференций. Запустить кастомное ядро " +
            "отдельным бинарём на Android невозможно, поэтому эта функция встроена в штатное ядро."
    override val useTelemostCookies = "Использовать cookies Telemost"
    override val useTelemostCookiesSubtitle = "Подставлять cookies при подключении к Telemost"
    override val hideTunTitle = "Скрывать интерфейс tun0 (root)"
    override val hideTunSubtitle = "Устанавливает Zygisk-модуль, скрывающий VPN-интерфейс от других приложений. Нужен root (Magisk) и перезагрузка."
    override val hideTunDisclaimer = "Внимание: функция использует root-доступ (su). Автор ПО не несёт ответственности за любые повреждения, потерю данных или причинение вреда устройству вследствие использования root."
    override val hideModuleRebootTitle = "Требуется перезагрузка"
    override val hideModuleRebootMessage = "Модуль скрытия установлен. Чтобы скрытие заработало, нужно перезагрузить устройство. Перезагрузить сейчас?"
    override val rebootNow = "Перезагрузить"
    override val rebootLater = "Позже"
    override val hideModuleInstalled = "Модуль скрытия установлен"
    override val hideModuleActive = "Скрытие уже активно"
    override val hideModuleFailed = "Не удалось установить модуль (нужен root и Zygisk)"
    override val hideModuleDisabled = "Скрытие отключено (применится после перезагрузки)"
    override val shareHotspotTitle = "Раздавать VPN на точку доступа (root)"
    override val shareHotspotSubtitle = "Пропускает трафик устройств, подключённых к вашей точке доступа, через VPN. Включите точку доступа и подключитесь к VPN. Требуется root."
    override val shareHotspotDisclaimer = "Внимание: функция использует root-доступ (su) и меняет правила маршрутизации/iptables. Автор ПО не несёт ответственности за любые повреждения."
    override val rootGranted = "Root-доступ получен"
    override val rootDenied = "Root-доступ не предоставлен"
    override val telemostCookieHeader = "Заголовок Cookie для Telemost"
    override val cookiesLoaded = "Cookies загружены"
    override val cookiesReadFailed = "Не удалось прочитать файл"
    override val loadFromFile = "Загрузить из файла (cookies.txt)"
    override val notifConnected = "Подключено"
    override fun notifConnectedMode(mode: String) = "$mode подключён"
    override val notifWaitingNetwork = "Ожидание сети…"
    override val notifReconnecting = "Переподключение…"
    override val notifWaitingTransport = "Ожидание транспорта…"
    override val notifConnecting = "Подключение…"
    override val notifAddLocation = "Сначала добавьте локацию"
    override val notifAddProxy = "Сначала добавьте прокси"
    override val notifAddVkLink = "Сначала добавьте ссылку на звонок VK"
    override val notifConnectionFailed = "Не удалось подключиться"
    override val notifTunnelFailed = "Сбой туннеля"
    override val notifVpnTunnelError = "Ошибка VPN-туннеля"
    override val notifSplitTunnelError = "Ошибка раздельного туннелирования"
    override val notifStop = "Стоп"
    override val notifVkCaptcha = "VK просит капчу — нажмите, чтобы решить"

    override val widgetDisconnected = "Отключено"
    override val widgetNoLocation = "Локация не выбрана"
    override val widgetSettingsTitle = "Оформление виджета"
    override val widgetTheme = "Тема"
    override val widgetThemeDark = "Тёмная"
    override val widgetThemeLight = "Светлая"
    override val widgetThemeTransparent = "Прозрачная"
    override val widgetOpacity = "Непрозрачность фона"
    override val widgetCorners = "Скругление углов"
    override val widgetCornersSmall = "Малое"
    override val widgetCornersMedium = "Среднее"
    override val widgetCornersRound = "Круглое"
    override val widgetAccent = "Акцент"
    override val widgetShowSpeed = "Показывать скорость"
    override val widgetShowControls = "Кнопки «Авто» и ‹ ›"
    override val widgetDone = "Готово"
    override val vkCaptchaTitle = "Капча VK"
    override fun proxyManualSetup(httpHostPort: String) =
        "Системный прокси сам не включается (нет GNOME/KDE) — укажите в браузере HTTP-прокси $httpHostPort"
    override val noFileSelected = "Файл не выбран"
    override val qrImported = "QR-код импортирован"
    override val importedFromLink = "Импортировано по ссылке"
    override val qrNotRecognized = "QR-код в файле не распознан"
    override fun cannotOpenFilePicker(msg: String) = "Не удалось открыть выбор файла: $msg"
    override val configCopied = "Конфигурация скопирована"
    override val copied = "Скопировано"
    override val qrTooLarge = "Конфигурация слишком большая для QR-кода. Используйте «Копировать» или «Поделиться»."
    override val shareScanOrCopy = "Отсканируйте QR-код или скопируйте ссылку"
    override val closeAction = "Закрыть"
    override val adminRightsTitle = "Права администратора"
    override val tunNeedsAdminBody = "Режим «Туннель» создаёт сетевой адаптер и меняет таблицу маршрутов — для этого нужны права администратора. YPtun перезапустится и запросит их. Режим «Прокси» работает без них."
    override val restartAsAdmin = "Перезапустить"
    override val otherVpnDetectedTitle = "Запущен другой VPN"
    override fun otherVpnDetectedBody(names: String) =
        "Похоже, уже работает другой VPN-клиент ($names). Он занимает сетевой адаптер и может помешать подключению. Завершить его?"
    override val closeOtherVpn = "Завершить и подключиться"
    override val connectAnyway = "Подключиться всё равно"
    override val vkCallLink = "Ссылка на звонок VK"
    override fun vkCallLinkBody(name: String) =
        "Вставьте ссылку-приглашение VK Звонков для «$name». Можно вставить несколько ссылок " +
            "(по одной на строку), чтобы распределить туннель между звонками и повысить скорость."
    override val next = "Далее"
    override val later = "Позже"
    override val download = "Скачать"
    override val updateAvailable = "Доступно обновление"
    override val sizeUnknown = "Размер неизвестен"
    override val noLogEntries = "Нет записей"
    override fun logEntriesCount(n: Int) = "Записей: $n"
    override val locationSettingsTitle = "Настройки локации"
    override val lockedLocationNotice = "Подключение из зашифрованной подписки: адреса, токены и ключи скрыты и не копируются. Удалить его можно в списке."
    override val settingsSearchHint = "Поиск по настройкам"
    override val settingsSearchEmpty = "Ничего не найдено"
    override val proxyLinkOrConfig = "Ссылка прокси или конфигурация"
    override val proxyLink = "Ссылка прокси"
    override val fieldName = "Название"
    override val locationNamePlaceholder = "Название локации"
    override val engineSection = "Движок"
    override val proxySection = "Прокси"
    override val proxySectionSubtitle =
        "Вставьте ссылку vless/vmess/trojan/ss, конфигурацию AmneziaWG или JSON-исходящего sing-box"
    override val mainProxySection = "Основной прокси"
    override val additionalProxySection = "Второй прокси"
    override val additionalProxySubtitle =
        "Поверх основного: трафик → основной прокси → этот"
    override val enableAdditionalProxy = "Дополнительный прокси (каскад)"
    override val secondProxySameAsMain =
        "Это тот же сервер, что и основной прокси — каскад сам в себя не имеет смысла"
    override val enableWarp = "Включить WARP"
    override val warpModeSection = "Сторона подключения WARP"
    override val warpModeClient = "На клиенте"
    override val warpModeServer = "На сервере"
    override val warpModeClientSubtitle = "Сначала WARP → затем VLESS"
    override val warpModeServerSubtitle = "Сначала VLESS → на выходе WARP"
    override val warpProtocolSection = "Протокол WARP"
    override val warpProtocolWg = "WireGuard"
    override val warpProtocolAwg = "AmneziaWG"
    override val warpProtocolWgSubtitle = "Обычный WireGuard (официальная регистрация Cloudflare). Режется DPI у части провайдеров"
    override val warpProtocolAwgSubtitle = "AmneziaWG с обфускацией — проходит там, где WireGuard блокируют"
    override val warpResetConfigButton = "Пересоздать профиль WARP"
    override val warpResetConfigSuccess = "Конфиг WARP сброшен. При подключении создастся чистый профиль (порт 894, I1)"
    override val freeturnTransportSection = "Транспорт Freeturn"
    override val freeturnTransportSubtitle = "Адрес ретранслятора VK TURN и обфускация"
    override val wireguardSubtitle = "Туннель sing-box подключается через локальный слушатель freeturn"
    override val proxyOverVkturn = "Прокси поверх VK-TURN (необязательно)"
    override val proxyOverVkturnSubtitle =
        "Добавить прокси vless/vmess/trojan/ss поверх туннеля WireGuard"
    override val enableProxy = "Включить прокси"
    override val vkCallLinksSection = "Ссылки на звонки VK"
    override val vkCallLinksSubtitle =
        "Личная ссылка-приглашение VK Звонков (обязательно). Можно добавить до 5 — каждый " +
            "дополнительный звонок прибавляет пропускную способность (туннель распределяется между ними)."
    override fun vkCallLinkNumbered(n: Int) = "Ссылка на звонок VK $n (необязательно)"
    override val additionalCalls = "Дополнительные звонки"
    override val coreSection = "Ядро"
    override val coreSubtitle = "«Авто» выбирает Xray для xhttp, иначе sing-box"
    override val coreSubtitleXrayOnly = "xhttp — только Xray, sing-box недоступен"
    override val connectionType = "Тип подключения"
    override val vp8Options = "Параметры VP8"
    override val vp8OptionsSubtitle = "Тонкая настройка производительности потока"
    override fun subscriptionsUpdatedCount(n: Int) = "Подписки обновлены: $n"
    override val subscriptionsUpdated = "Подписки обновлены"
    override val subscriptionsUpdateFailed = "Не удалось обновить подписки — проверьте интернет"
    override val subscriptionDeleted = "Подписка удалена"
    override val subscriptionsDeleted = "Подписки удалены"
    override val configsDeleted = "Конфигурации удалены"
    override val customLocations = "Свои локации"
    override val addRelaySetup = "Настройка подключения"
    override val importHint = "Сканируйте QR, вставьте URI или импортируйте файл"
    override val importedFromClipboard = "Импортировано из буфера обмена"
    override val pingOffline = "Не в сети"
    override val pingOnline = "В сети"
    override val pingChecking = "Проверка…"
    override val pingVerify = "Нажмите для проверки доступности"
    override val connectivityCheck = "Проверка соединения"
    override val pingSettings = "Пинг"
    override val pingSettingsSubtitle = "Способ, потоки, таймаут, точность"
    override val pingMethod = "Способ пинга"
    override val pingTarget = "Сайт для пинга"
    override val pingTargetHint = "Например: https://google.com"
    override val savePingResultsTitle = "Сохранять результаты пингов"
    override val savePingResultsSubtitle =
        "Показывать последние результаты при повторном открытии приложения"
    override val showAliveCountTitle = "Счётчик доступных серверов"
    override val showAliveCountSubtitle =
        "В шапке подписки показывать «живые/всего» по последнему пингу"
    override val showPingControlsTitle = "Пауза пинга и его процесс"
    override val showPingControlsSubtitle =
        "Кнопки паузы/остановки при пинге и строка «Проверено N из M» под подпиской"
    override val appearanceTitle = "Оформление"
    override val appearanceSubtitle = "Иконка приложения"
    override val appIconHint = "Иконка на рабочем столе сменится через пару секунд. Если лаунчер оставил старую или убрал значок — добавьте приложение на экран заново."
    override val appIconWithCat = "С котом"
    override val appIconNoCat = "Без кота"
    override val appIconNames = listOf("Классика", "Океан", "Закат", "Мята", "Фиалка", "Золото", "Небо", "Неон", "Солнце", "Светлая")
    override val pingTimeoutTitle = "Таймаут пинга"
    override val pingTimeoutSubtitle = "Сколько ждать ответа сервера (2–15 с)"
    override val pingPrecisionTitle = "Точность пинга"
    override val pingPrecisionSubtitle = "Сколько раз измерять: показывается лучшее время. Если сервер не ответил с первого раза, он не перепроверяется."
    override val pingPrecisionSingle = "Одинарный"
    override val pingPrecisionDouble = "Двойной"
    override val pingPrecisionTriple = "Тройной"
    override fun secondsShort(n: Int) = "$n с"
    override val freeServersLimitTitle = "Лимит бесплатных серверов"
    override val freeServersLimitSubtitle = "Сколько серверов брать в «Бесплатных серверах»: первые N по приоритету источников. Больше — дольше проверка."
    override val freeServersLimitUnlimited = "Без лимита"
    override val freeServersToBackground = "Свернуть"
    override val freeServersPagesTitle = "Источник: GitHub Page"
    override val freeServersPagesSubtitle = "Бесплатные серверы брать из единого списка (до 20 000 vless-ссылок со всего GitHub, обновляется раз в час). Выкл — прежние источники"
    override val pingThreadsTitle = "Потоки пинга"
    override val pingThreadsSubtitle = "Сколько локаций проверять одновременно (1–30) — и для пинга, и для кнопки Авто"
    override val pingModeAuto = "Авто"
    override val pingModeTcp = "TCP"
    override val pingModeIcmp = "ICMP"
    override val pingModeProxyGet = "Через прокси GET"
    override val pingModeProxyHead = "Через прокси HEAD"
    override val pingResultLabel = "Результат пинга"
    override val pingResultTime = "Время"
    override val pingResultIcon = "Значок"
    override val pingResultBoth = "Значок и значение"
    override val scanQrTitle = "Сканирование QR"
    override val readyToScan = "Готово к сканированию"
    override val subscriptionOrLocationUri = "Подписка или URI локации"
    override val cameraPermissionDenied = "Доступ к камере запрещён"
    override val cameraUnavailable = "Камера недоступна"
    override val upToDate = "Установлена последняя версия"
    override fun latestAlreadyDownloaded(channel: String) = "Последняя сборка $channel уже скачана"
    override fun channelUpdateAvailable(channel: String, version: String) = "Доступно обновление $channel: $version"
    override fun checkingChannel(channel: String) = "Проверка $channel…"
    override val updateServiceUnavailable = "Служба обновлений недоступна"
    override val updateCheckFailed = "Не удалось проверить обновления"
    override val allowInstallUpdates = "Разрешите YPtun устанавливать обновления и нажмите «Скачать» снова"
    override val locationQr = "QR локации"
    override val subscriptionQr = "QR подписки"
    override val subscriptionUpdated = "Подписка обновлена"
    override val subscriptionNotUpdated = "Подписка не обновлена"
    override fun subscriptionExpiry(dateTime: String, daysLeft: Long) =
        if (daysLeft < 0) "истекла $dateTime" else "до $dateTime"
    override fun subscriptionEvery(hours: Int) = "Обновление каждые $hours ч"
    override fun subscriptionUpdatedAt(dateTime: String) = "Обновлена $dateTime"
    override fun subscriptionUntil(date: String) = "до $date"
    override val subscriptionExpiringSoon = "Подписка скоро закончится"
    override fun subscriptionExpiryFull(dateTime: String, daysLeft: Long) = when {
        daysLeft < 0 -> "истекла $dateTime"
        daysLeft == 0L -> "до $dateTime · сегодня"
        else -> "до $dateTime · через $daysLeft дн."
    }
    override val updateBannerTitle = "Обновите приложение"
    override val updateBannerAction = "Обновить"
    override val updateManual = "Скачать с GitHub"
    override val addLocationFirst = "Сначала добавьте локацию"
    override val completeActiveLocationFirst = "Сначала завершите настройку активной локации"
    override val addValidLocationFirst = "Сначала добавьте корректную локацию"
    override val encryptionKey = "Ключ шифрования"
    override val serverHost = "Хост сервера"
    override val transportToRelay = "Транспорт (до TURN-ретранслятора)"
    override val modeTunnelPayload = "Режим (нагрузка туннеля)"
    override val obfuscationProfile = "Профиль обфускации"
    override val obfuscationKey = "Ключ обфускации"
    override val streamsParallel = "Потоки (параллельные ретрансляторы)"
    override val privateKey = "Приватный ключ"
    override val peerPublicKey = "Публичный ключ пира"
    override val addressField = "Адрес"
    override val listenPort = "Порт прослушивания"
    override val allowedIps = "Разрешённые IP"
    override val muxMultiplex = "Mux (мультиплексирование)"
    override val muxProtocol = "Протокол Mux"
    override val maxStreamsField = "Макс. потоков"
    override val sniffDestination = "Определение назначения (sniff)"
    override val tlsFragmentXray = "Фрагментация TLS (анти-DPI, Xray)"
    override val coreAuto = "Авто"
    override fun advancedCoreSettings(core: String) = "Дополнительные настройки $core"
    override val settingsSectionConnection = "ПОДКЛЮЧЕНИЕ"
    override val notificationsSettingsTitle = "Уведомления"
    override val notificationsSettingsSubtitle = "Скорость и пинг в шторке, окончание подписки"
    override val advancedSettingsTitle = "Дополнительно"
    override val advancedSettingsSubtitle = "Движок VLESS, схемы URL, редактор конфигураций"
    override val aboutTitle = "О приложении"
    override val aboutSubtitle = "обновления, журнал, помощь"
    override val coreVersionsLabel = "Версии ядер"
    override val themeSection = "Тема"
    override val startupSection = "Поведение"
    override val alwaysRunAsAdminTitle = "Всегда запускать с правами администратора"
    override val alwaysRunAsAdminSubtitle = "Запрашивать права при каждом старте Windows — для TUN, Zapret Root и теста ALT"
    override val alwaysRunAsAdminActiveSubtitle = "Сейчас запущен с правами администратора — будут запрашиваться при каждом старте"
    override val alwaysRunAsAdminDeclined = "Запрос прав отменён — автозапуск с правами отключён"
    override val homeButtonsSection = "Кнопки"
    override val homeListSection = "Список конфигураций"
    override val homeSubscriptionsSection = "Подписки"
    override val listViewTitle = "Вид списка"
    override val listViewSubtitle = "Как выглядят главный экран и список серверов"
    override val deletionSection = "Удаление"
    override val pingSettingsTitle = "Настройки пинга"
    override val pingSpeedSection = "Скорость проверки"
    override val menuCleanupSection = "Очистка"
    override val settingsSectionApp = "Приложение"
    override val settingsSectionMore = "Ещё"
    override val notificationVpnSection = "Уведомление VPN"
    override val advancedConfigsSection = "Конфигурации и ссылки"
    override val helpSection = "Помощь"
    override val deviceSection = "Устройство"
    override val addTitle = "Добавить"
    override val addLinkLabel = "Ссылка, ключ или конфигурация"
    override val addPaste = "Вставить"
    override val addLinkHint = "JSON Xray/sing-box, AmneziaWG, OpenVPN .ovpn или ссылки — по одной в строке"
    override val addButton = "Добавить"
    override val addFromQr = "QR-код"
    override val addFromFile = "Из файла"
    override val addNoSubscriptionSection = "Нет подписки?"
    override val addFreeServersSubtitle = "Найдём рабочие в открытых списках"
    override val addManualTitle = "Создать вручную"
    override val addManualSubtitle = "olcRTC, VK-TURN, Turnable, WireGuard и другие"
    override val addDetectedJson = "Конфигурация JSON"
    override val freeServersHowMany = "Сколько проверить"
    override val freeServersSourceSection = "Источник"
    override val freeServersFind = "Найти серверы"
    override val manualIntro = "Выберите, через что пойдёт трафик. Поля для выбранного типа — на следующем шаге."
    override val manualViaServices = "Через звонки и сервисы"
    override val manualOwnServer = "Свой сервер"
    override val manualLinkNote = "VLESS, VMess, Trojan, Shadowsocks и Hysteria2 добавляются ссылкой — вставьте её на прошлом экране."
    override val engineStealthName = "olcRTC"
    override val engineStealthDesc = "Туннель через комнату видеозвонка: Телемост, Jazz, MTS Link, DION, Kontur Talk, VK Calls, Jitsi"
    override val engineChainName = "olcRTC + прокси"
    override val engineChainDesc = "Ваш прокси внутри туннеля olcRTC"
    override val engineVkTurnDesc = "WireGuard через TURN-серверы звонков VK"
    override val engineOpenFluxDesc = "Через Яндекс Документы или звонок MAX до своей ноды"
    override val engineWireguardDesc = "Файл .conf или ключи вручную"
    override val engineSnolcDesc = "Зашифрованный туннель по TCP до своей ноды"
    override val engineMasterDnsDesc = "Туннель через DNS-запросы — когда открыт только DNS"
    override val engineStandardName = "Прокси напрямую"
    override val engineStandardDesc = "VLESS, VMess, Trojan, Shadowsocks — из ссылки или подписки"
    override val engineGroupProxy = "Прокси"
    override val engineTypeTitle = "Тип подключения"
    override val howToConnectSection = "Как подключаться"
    override val extraProtectionSection = "Дополнительная защита"
    override val warpSubtitle = "Выход в интернет через Cloudflare WARP"
    override val autoInstallTitle = "Установить сервер на VPS"
    override val autoInstallText = "Подключимся к вашему VPS по SSH, поставим сервер и сами заполним поля ниже. Нужны только IP и пароль."
    override val autoInstallButton = "Установить на VPS"
    override val autoInstallOrManual = "Или заполните поля ниже вручную"
    override val deleteLocationButton = "Удалить сервер"
    override val subscriptionActionRefresh = "Обновить"
    override val subscriptionActionShare = "Поделиться"
    override val subscriptionActionPanel = "Панель"
    override val subscriptionForAllServers = "Для всех серверов подписки"
    override fun addDetectedMany(n: Int) = "Ссылок: $n"
    override fun addDetectedSubscription(host: String) = if (host.isBlank()) "Подписка" else "Подписка · $host"
    override fun addDetectedKey(proto: String) = "Ключ $proto"
    override fun addDetectedConfig(kind: String) = "Конфигурация $kind"
    override fun subscriptionExpiresIn(date: String, days: Long) = if (days < 0) "Закончилась $date" else "До $date · ещё $days ${ruPlural(days.toInt(), "день", "дня", "дней")}"
    override fun subscriptionServersCount(total: Int, alive: Int?) = "Серверов: $total" + (alive?.let { " · отвечают $it" } ?: "")
}

object EnStrings : Strings {
    override val languageName = "English"
    override val navConnection = "Connection"
    override val navSettings = "Settings"
    override val connectionTime = "Connection time"
    override val refreshSubscriptions = "Refresh subscriptions"
    override val configurations = "CONFIGURATIONS"
    override val labelSetup = "SETUP"
    override val labelStop = "STOP"
    override val labelStart = "START"
    override val addCustomLocation = "Add custom location"
    override val addSubscription = "Add subscription"
    override val groupPinToTop = "Pin to top"
    override val groupUnpinFromTop = "Unpin"
    override val groupSortByPing = "Sort by ping"
    override val groupAutoUpdate = "Auto-update"
    override val refreshThisSubscription = "Update subscription"
    override val renameSubscription = "Rename"
    override val renameSubscriptionHint = "An empty name restores the original"
    override val subscriptionLink = "Subscription link"
    override val subscriptionLinkHint = "New link (http/https). Servers, names and settings are kept and the subscription refreshes from it right away."
    override val subscriptionLinkReadOnlyHint = "This subscription's link cannot be changed"
    override val subscriptionLinkRejected = "Link rejected: it must be an http/https address that no other subscription uses"
    override val subscriptionCascadeTitle = "Cascade for the whole subscription"
    override val subscriptionCascadeHint = "Proxy link (vless://, vmess://, trojan://, ss://). It becomes the second proxy of every server in the subscription and survives refreshes. Empty — remove"
    override val subscriptionCascadeApply = "Apply to all"
    override val subscriptionCascadeRemove = "Remove cascade"
    override val subscriptionCascadeRejected = "Cascade rejected: a working proxy link is needed (vless://, vmess://, trojan://, ss://)"
    override val subscriptionCopyJson = "Copy subscription JSON"
    override val subscriptionJsonCopied = "JSON copied ✓"
    override val subscriptionJsonEmpty = "Nothing to copy: the subscription servers cannot be expressed as JSON"
    override val exitApp = "Quit"
    override val simpleModeShort = "Simple"
    override val simpleModeTunnel = "Tunnel"
    override val simpleModeProxy = "Proxy"
    override val simpleModeRuNoAds = "RU no ads"
    override val simpleModeRuWithAds = "RU with ads"
    override val simpleModeServersTitle = "Servers"
    override val freeServersAvailableFmt = "Working servers available: %d"
    override val reorderDone = "Done"
    override val reorderButton = "Order"
    override val zapretTitle = "Zapret (DPI bypass)"
    override val zapretSubtitleExists = "Location already created (only 1 allowed)"
    override val zapretSubtitleFree = "Free local DPI bypass without a server (1 location)"
    override val zapretSubtitleFreeShort = "Free local DPI bypass without a server"
    override val zapretCreatedSnackbar = "Zapret (DPI) location created"
    override val ownVlessDesc = "Your own VLESS server: paste a link or fill in the fields manually"
    override val ownHysteria2Desc = "Your own Hysteria 2 server (QUIC): paste a link or fill in the fields manually"
    override val ownSstpDesc = "Your own SSTP server: paste a link or fill in the fields manually"
    override val ownNaiveDesc = "Your own Naïve server (HTTPS/QUIC): paste a link or fill in the fields manually"
    override val panelSectionTitle = "YPtun Panel"
    override val panelInstallTitle = "Install YPtun Panel"
    override val panelInstallSubtitle = "Deploy the web panel for managing servers and nodes on your own VPS"
    override val lockedVkAutoCallHint = "If you are signed in to VK, a call is created automatically (you can leave this empty)."
    override val lockedVkTeamsOptionalHint = "Optional for VK Teams (leave empty or provide a fallback link)."
    override val lockedVkAutoCreateLabel = "Auto-create VK call (when signed in)"
    override val lockedVkAuthModeTitle = "VK auth mode (qWDTT)"
    override val lockedAuthAuto = "Auto"
    override val lockedAuthAccount = "VK Account"
    override val lockedAuthAnonymous = "Anonymous"
    override val lockedRawModeLabel = "Raw mode (SOCKS5 without WireGuard)"
    override val lockedVideoObfsLabel = "Video obfuscation (audio by default)"
    override val lockedTurnTcpLabel = "TURN over TCP (instead of UDP)"
    override val lockedAutoCaptchaLabel = "Auto-solve VK captcha"
    override val lockedTurnStreamsLabel = "TURN streams (0 = auto)"
    override val serverRestart = "Restart"
    override val serverUninstallVps = "Remove from VPS"
    override val serverClose = "Close"
    override val serverCancel = "Cancel"
    override val newYearThemeTitle = "New Year theme"
    override val newYearThemeOn = "On (Dec 26 – Jan 14)"
    override val newYearThemeOff = "Off"
    override val ofInstallTitle = "OpenFlux exit node auto-install"
    override val ofInstallDescFmt = "Connects to your VPS via SSH, downloads OpenFlux, and starts the exit node as a systemd service (%s)."
    override val ofVpsHostLabel = "VPS IP/host"
    override val ofSshLoginLabel = "SSH login"
    override val ofSshPortLabel = "Port"
    override val ofDirectPortSuffix = "VPS port"
    override val ofCupsRoomsSuffix = "rooms (empty = create)"
    override val ofLinksSuffix = "links (one per line)"
    override val ofSecretAutoHint = "An encryption key (AES-256-GCM) will be generated automatically and saved to the location."
    override val ofMaxTokenLabel = "Exit node MAX token"
    override val ofMaxTokenHint = "A separate account that the client calls. Stored only on the VPS."
    override val ofMailruLinksLabel = "Mail.ru links (one or more)"
    override val ofCupsRoomsLabel = "cups.online rooms (empty = create on VPS)"
    override val ofTelemostLinksLabel = "Telemost links (one or more)"
    override val ofYandexDocLinksLabel = "Yandex Doc links (one or more)"
    override val ofCupsPlaceholder = "Leave empty to auto-create\nor paste an existing list / links"
    override val ofCupsSupportHint = "Leave empty and the node will automatically create the selected number of rooms on interview.cups.online and save them to the location."
    override val ofMultiLinksSupportHint = "You can enter multiple links, one per line — the node and client combine them into multi-rooms for speed."
    override val ofCupsCountTitle = "cups.online room count (multi-rooms)"
    override val ofCupsCustomCountFmt = "Custom room count (%s)"
    override val ofNodeModeTitle = "Node mode"
    override val ofNodeModeL3 = "L3 (fast, 3x speed)"
    override val ofNodeModeL4 = "L4 (compatible)"
    override val ofNodeModeL3Hint = "Packet mode L3 (CAP_NET_RAW + RST rule only for the node IP) is much faster than L4 — recommended for multi-transport."
    override val ofNodeModeL4Hint = "Stream mode L4 (gVisor) works without iptables/raw sockets, but limits throughput."
    override val ofInstallError = "Installation error"
    override val ofDone = "Done"
    override val ofRunning = "Installing…"
    override val ofInstallOrUpdate = "Install / Update"
    override val edManualSetupFmt = "%s — manual setup"
    override val edServerAddress = "Server address"
    override val edPort = "Port"
    override val edUsername = "Username (login)"
    override val edPassword = "Password"
    override val edPasswordAuth = "Password (auth)"
    override val edSniDefaultHost = "Defaults to server address"
    override val edAlpnComma = "ALPN (comma-separated)"
    override val edPortHopping = "Port hopping (mport / ports)"
    override val edPortHoppingPlaceholder = "e.g. 443,5000-6000"
    override val edObfsType = "Obfuscation type (obfs)"
    override val edObfsPlaceholder = "salamander, gecko, or leave empty"
    override val edObfsPassword = "Obfuscation password"
    override val edMinPacketSize = "Min packet size (minPacketSize)"
    override val edMaxPacketSize = "Max packet size (maxPacketSize)"
    override val edUpMbps = "Upload speed (Mbps)"
    override val edDownMbps = "Download speed (Mbps)"
    override val edAutoZero = "0 = auto"
    override val edAllowInsecureTitle = "Allow insecure TLS"
    override val edAllowInsecureSubtitle = "allowInsecure — skip server certificate verification"
    override val edTransport = "Transport"
    override val edSecurity = "Security"
    override val edNaiveQuicSubtitle = "naive+quic:// instead of naive+https://"
    override val olcInstallTitle = "Install olcRTC on VPS"
    override val olcInstallDescFmt = "Connects to your VPS via SSH and starts one olcRTC process per room (%s). The encryption key is generated on the server and saved to the location with the rooms."
    override val olcServiceLabel = "Service"
    override val olcTransportLabel = "Transport"
    override val olcJitsiInstance = "Jitsi instance"
    override val olcRoomsLabelFmt = "Rooms (one per line, up to %s)"
    override val olcServerDns = "Server DNS"
    override val olcAppliedNote = "\nRooms and key saved to the location."
    override val pnTitleFmt = "YPtun Panel (v%s)"
    override val pnDescFmt = "Deploys the YPtun Panel Docker container on a Debian/Ubuntu VPS. Inside the panel under Server Artifacts, you can download cores from GitHub for client version %s in 1 click."
    override val pnInstalledFmt = "Panel installed (ref: %s)."
    override val pnAdminUrlFmt = "Admin URL: %s"
    override val pnSshTunnelFmt = "SSH tunnel (if no domain):\n%s"
    override val pnCopySsh = "Copy SSH"
    override val pnOpenPanel = "Open panel"
    override val pnVpsHostLabel = "VPS IP or domain"
    override val pnPanelPort = "Panel port"
    override val pnPanelDomainOpt = "Domain / URL (opt.)"
    override val pnAccessTitle = "Panel access:"
    override val pnAccessPublic = "By IP / domain (0.0.0.0)"
    override val pnAdminUser = "Admin login"
    override val pnAdminPass = "Admin password"
    override val pnInstallBtn = "Install panel"
    override val pnInstallingBtn = "Installing…"
    override val pnInstallError = "Panel installation error"
    override val mdnsLbAuto = "Adaptive"
    override val mdnsLbLowestLatency = "Lowest latency"
    override val mdnsLbRoundRobin = "Round-robin"
    override val mdnsLbWeighted = "Weighted"
    override val mdnsResolversTitle = "DNS resolvers"
    override val mdnsModeAuto = "Auto (Smart Pool)"
    override val mdnsModeCustom = "Custom / DoT / DoH"
    override val mdnsResolversFieldLabel = "DNS resolvers (UDP / TCP / DoT / DoH)"
    override val mdnsResolversFieldHint = "Comma- or newline-separated. Supports IP, CIDR (192.168.1.0/30), tcp://, dot://, https://, and auto."
    override val mdnsSmartPoolTitle = "Smart Pool over list"
    override val mdnsSmartPoolReqHint = "Enabled automatically: required for DoT / DoH / TCP and \"auto\"."
    override val mdnsSmartPoolOptHint = "Verifies tunnel reachability and prevents rate-limiting (turn off for your VPS's direct IP)."
    override val mdnsAutoActiveTitle = "Auto resolver discovery active (auto)"
    override val mdnsAutoActiveDescFmt = "Smart Pool selects up to %s working DNS servers from the built-in catalog (~5000+ servers), tests each with a real tunnel request, and remembers the fastest."
    override val mdnsAutoActiveNote = "Important: \"auto\" requires an NS record pointing your tunnel domain to your VPS. If your server runs in direct IP mode without NS delegation, switch to \"Custom / DoT / DoH\" and disable Smart Pool."
    override val mdnsLbTitle = "Smart Pool balancing"
    override val mdnsPoolSizeTitle = "Max active resolvers in pool"
    override val mdnsCountryLabel = "Preferred country (ISO, optional)"
    override val mdnsCountryPlaceholder = "RU, DE, NL — or empty for all"
    override val vkAccountTitle = "VK account"
    override val vkAccountSubtitle = "VK authorization for freeturn, qWDTT, and Turnable"
    override val addPasteSubtitle = "Links, Xray/sing-box JSON, AmneziaWG, and OpenVPN .ovpn"
    override val visitSubscriptionPage = "Visit subscription page"
    override val sshAuthUseKey = "Sign in with SSH key"
    override val sshPasswordLabel = "SSH password"
    override val sshKeyLabel = "Private SSH key"
    override val sshKeyPassphraseLabel = "Key passphrase (if any)"
    override val sshKeyLoadFromFile = "Load from file"
    override val telegramProxyTitle = "Telegram proxy"
    override val telegramProxySubtitle = "Background SOCKS5 for Telegram. First enable needs internet — then set the address in Telegram's proxy settings (or tap \"Open Telegram\")."
    override val telegramProxyNotifActive = "Telegram proxy active"
    override val telegramProxyRegionNote = "⚠️ Works in some regions only (mainly Russia) and not on every ISP."
    override val telegramProxyGenerating = "Generating config… (internet required)"
    override val telegramProxyRunning = "Active"
    override val telegramProxyError = "Error"
    override val telegramProxyLogin = "Login"
    override val telegramProxyPassword = "Password"
    override val telegramProxyCopyLink = "Copy"
    override val telegramProxyLinkCopied = "Link copied"
    override val telegramProxyOpen = "Open"
    override val groupDelete = "Delete subscription"
    override val delete = "Delete"
    override val cancel = "Cancel"
    override fun selectedCount(count: Int) = "Selected: $count"
    override val deleteSubscriptionTitle = "Delete subscription?"
    override fun deleteSubscriptionMessage(count: Int) =
        "All configurations of this subscription ($count) will be removed."
    override val deleteAllSubscriptionsTitle = "Delete all subscriptions?"
    override val deleteAllSubscriptionsMessage =
        "All subscription configurations will be removed. Custom locations are kept."
    override val deleteAllConfigsTitle = "Delete all configs?"
    override val deleteLocationTitle = "Delete config?"
    override val deleteLocationMessage = "This location will be removed. This cannot be undone."
    override val deleteAllConfigsMessage =
        "All configurations and subscriptions will be removed. This cannot be undone."
    override val menuDeleteAllSubscriptions = "Delete all subscriptions"
    override val menuDeleteAllConfigs = "Delete all configs"
    override val menuAutoConnect = "Auto (fastest)"
    override val autoButtonLabel = "Auto"
    override val autoConnectSearching = "Finding the fastest server…"
    override val autoConnectNoServers = "No ready servers"
    override val autoConnectFailed = "Couldn't connect to any server"
    override fun autoConnectConnected(name: String) = "Connected: $name"
    override val menuDeleteUnreachable = "Delete unreachable"
    override val menuDeleteDuplicates = "Delete duplicates"
    override val createFolder = "Create group"
    override val folderEmpty = "Group is empty — add locations via long-press"
    override val folderRename = "Rename"
    override val folderDelete = "Delete group"
    override val folderDeleteTitle = "Delete group?"
    override val folderDeleteMessage = "The group will be removed. Its locations and subscriptions are not deleted — they return to the main list."
    override val newFolderTitle = "New group"
    override val folderNameHint = "Group name"
    override val moveToFolder = "To group"
    override val removeFromFolder = "Remove from groups"
    override val chooseFolderTitle = "Choose a group"
    override val newFolderOption = "New group…"
    override val folderCreate = "Create"
    override val folderSave = "Save"
    override val deleteUnreachableTitle = "Delete unreachable?"
    override val deleteUnreachableMessage =
        "Custom locations that were unreachable on the last ping will be removed. Subscriptions are not touched."
    override val deleteDuplicatesTitle = "Delete duplicates?"
    override val deleteDuplicatesMessage =
        "Duplicate custom locations with identical configuration will be removed (one copy kept). Subscriptions are not touched."
    override fun unreachableDeleted(count: Int) = "Unreachable removed: $count"
    override fun duplicatesDeleted(count: Int) = "Duplicates removed: $count"
    override val noUnreachableFound = "No unreachable locations found"
    override val noDuplicatesFound = "No duplicates found"
    override val settings = "Settings"
    override val dynamicTheme = "Dynamic theme"
    override val dynamicThemeOn = "Using Android system colors"
    override val dynamicThemeOff = "Using YPtun colors"
    override val lightTheme = "Light theme"
    override val lightThemeOn = "White canvas, system dark theme ignored"
    override val lightThemeOff = "Dark canvas"
    override val coloredPingTitle = "Color-coded ping"
    override val coloredPingOn = "Green (<150ms), yellow (<300ms), orange (≥300ms)"
    override val coloredPingOff = "Always green"
    override val animatedGlowTitle = "Wave button glow"
    override val animatedGlowOn = "Gentle micro-wave floating glow when connected"
    override val animatedGlowOff = "Static glow"
    override val routing = "Routing"
    override val routingSubtitle = "Bypass LAN/Russia, block ads, custom domains"
    override val trafficSettings = "Traffic settings"
    override val trafficSettingsSubtitle = "DNS, multiplexing, domain strategy"
    override val connectionSettings = "Connection settings"
    override val connectionSettingsSubtitle = "Mode, SOCKS5 proxy, per-app routing"
    override val subscriptionsSharing = "Subscriptions & sharing"
    override val updates = "Updates"
    override val applicationSettings = "Application settings"
    override val applicationSettingsSubtitle = "Auto-connect, delete confirmation"
    override val urlSchemes = "URL schemes"
    override val urlSchemesSubtitle = "Deep-link import and control"
    override val logs = "Logs"
    override val logsSubtitle = "Diagnostics and export"
    override val info = "INFORMATION"
    override fun version(v: String) = "Version: $v"
    override fun xrayVersion(v: String) = "Xray: $v"
    override fun singboxVersion(v: String) = "sing-box: $v"
    override fun vkturnVersion(v: String) = "VK-TURN (freeturn): $v"
    override fun wdttVersion(v: String) = "VK-TURN (WDTT): $v"
    override fun awgVersion(v: String) = "AmneziaWG: $v"
    override fun olcrtcVersion(v: String) = "OLCRTC: $v"
    override fun domainStrategyName(v: String) = when (v) {
        "prefer_ipv4" -> "Prefer IPv4"
        "prefer_ipv6" -> "Prefer IPv6"
        "ipv4_only" -> "IPv4 only"
        "ipv6_only" -> "IPv6 only"
        else -> v
    }
    override fun hwid(v: String) = "HWID: $v"
    override val community = "Community"
    override val termsOfUse = "Terms of Use"
    override val howToConnect = "How to connect?"
    override val featuresGuideTitle = "App features & settings guide"
    override val featuresGuideSubtitle = "Full description of every setting on GitHub"
    override val donate = "Support the project"
    override val donateSubtitle = "USDT · TON · GRAM — tap to copy the address"
    override val donateAddressCopied = "Wallet address copied"
    override val supportProjectThanks = "The project lives on your support — thank you!"
    override val supportCrypto = "Crypto"
    override val supportDonationAlertsHint = "Cards, SBP · for Russia"
    override val supportVpnSub = "VPN subscription from the developer"
    override val supportVpnSubHint = "Buy VPN from the author and support the project · Telegram @quofortpostbot"
    override val supportGithubStar = "Star the project on GitHub"
    override val supportGithubStarHint = "A free way to help the project"
    override val autoConnectTitle = "Auto-connect on launch"
    override val autoConnectSubtitle = "Connect to the selected config when the app opens"
    override val showAutoButtonTitle = "\"Auto\" button on Home"
    override val showAutoButtonSubtitle = "Round button next to Connect — pings all servers and connects to the fastest"
    override val showGroupAutoPickTitle = "Fastest-server button on subscriptions and groups"
    override val showGroupAutoPickSubtitle = "Button on a subscription, folder or custom list — pings its servers and connects to the fastest"
    override val energySaverTitle = "Energy-saver mode"
    override val energySaverSubtitle = "Lower battery use: less frequent health checks, no journal. May slow auto-recovery; applied on next connect"
    override val batteryOptTitle = "Disable battery optimization"
    override val batteryOptSubtitle = "Keeps the VPN alive in the background over long idle hours. Opens system settings"
    override val batteryOptDone = "Battery optimization already disabled ✓"
    override val confirmDeleteTitle = "Delete confirmation"
    override val confirmDeleteSubtitle = "Ask before deleting subscriptions and configs"
    override val allowConfigEditingTitle = "Allow editing configurations"
    override val allowConfigEditingSubtitle = "The location editor shows every configuration parameter for fine-tuning (AmneziaWG: Jc, Jmin, Jmax, S1–S4, H1–H4, I1–I5 and more). A wrong value breaks the tunnel"
    override val shareUniversalLinkTitle = "Universal link when sharing"
    override val shareUniversalLinkSubtitle = "On: a yptun:// link carrying the whole location (engine, proxy, settings). Off: the link of the specific protocol (vless://, freeturn://, …); OpenFlux, Snolc and MasterDNS have no link of their own, so they still share yptun://"
    override val awgTuningTitle = "AmneziaWG: fine-tuning"
    override val awgTuningHint = "Values must match the server. An empty field means the parameter is not set. Changes apply when the location is saved"
    override val wgProtocolTitle = "Protocol"
    override val wgLoadFile = "Load AWG/WG configuration file"
    override val wgLoaded = "Configuration loaded"
    override val wgReplaceFile = "Replace configuration file"
    override val wgMissingPrefix = "Missing: "
    override val wgConnectionTitle = "Connection (keys, addresses, peer)"
    override val language = "Language"
    override val dns = "DNS"
    override val remoteDnsLabel = "Remote DNS (via proxy)"
    override val remoteDns2Label = "Second remote DNS (optional)"
    override val directDnsLabel = "Direct DNS (bootstrap)"
    override val dnsFormatsHint = "Plain IP, or DoH/DoT/DoQ: https://dns.google/dns-query, tls://1.1.1.1, quic://dns.adguard-dns.com"
    override val domainStrategy = "Domain strategy"
    override val multiplexing = "Multiplexing"
    override val useMux = "Use Mux"
    override val useMuxSubtitle = "Faster, but may reduce connection stability"
    override val muxMaxConnections = "Max connections (1–64)"
    override val fragmentation = "Fragmentation (Xray)"
    override val useFragment = "Enable fragmentation"
    override val useFragmentSubtitle = "Splits TLS packets to evade DPI. Requires the Xray core."
    override val fragmentPackets = "Packets (tlshello or 1-3)"
    override val fragmentLength = "Length (e.g. 50-100)"
    override val fragmentInterval = "Interval, ms (e.g. 10-20)"
    override val mtuLabel = "MTU (1280–9000)"
    override val blockRuDomains = "Block RU domains"
    override val blockRuDomainsSubtitle = "Bundled list of Russian domains → 0.0.0.0. Requires the Xray core."
    override val fakeDnsTitle = "FakeDNS"
    override val fakeDnsSubtitle = "Answers DNS with synthetic IPs — apps never see the real address; the domain is resolved behind the proxy. A subscription config with its own fakedns is used as-is."
    override val saveAndApply = "Save & apply"
    override val routingTitle = "Routing & rules"
    override val bypassLan = "Bypass LAN"
    override val bypassLanSubtitle = "Local/private addresses go direct"
    override val showSystemApps = "System apps"
    override val bypassRussia = "Bypass Russia"
    override val bypassRussiaSubtitle = "RU sites & IPs go direct (geoip + geosite)"
    override val bypassChina = "Bypass China"
    override val bypassChinaSubtitle = "CN sites & IPs go direct (AliDNS + geoip + geosite)"
    override val blockAds = "Block ads"
    override val blockAdsSubtitle = "Reject ad / tracker domains"
    override val directDomains = "Direct domains"
    override val blockedDomains = "Blocked domains"
    override val domainsPlaceholder = "example.com, one per line"
    override val presets = "Presets"
    override val presetRuDirect = "Russia direct"
    override val presetCnDirect = "China direct"
    override val presetIrDirect = "Iran direct"
    override val presetAdsBlock = "Block ads"
    override val presetRuAds = "Russia + no ads"
    override val presetAllVpn = "All via VPN"
    override val presetReset = "Reset"
    override val sbRoutingAdvanced = "Sing-box routing (advanced)"
    override val sbRoutingAdvancedDesc =
        "Verbatim sing-box JSON. These run before the toggles above. " +
            "Rules example: [{\"domain_suffix\":[\"openai.com\"],\"outbound\":\"direct\"}]"
    override val sbRouteRulesLabel = "route.rules (JSON array)"
    override val sbRuleSetLabel = "rule_set (JSON array)"
    override val sbInvalidJsonArray = "Invalid JSON array"
    override val routingTabSimple = "Simple"
    override val routingTabRules = "Rules"
    override val routingTabHapp = "Profiles"
    override val routingShareAllButton = "Import / export all settings"
    override val routingShareAllTitle = "Routing settings"
    override val routingShareAllDesc = "Copy every profile as one yptun://routing link, or paste one to import."
    override val routingExportCopy = "Copy link"
    override val routingImportPaste = "Paste yptun://routing"
    override val routingImportApply = "Import"
    override val routingImportInvalid = "Invalid link"
    override val routingRulesTitle = "Routing rules"
    override val routingRulesDesc = "A custom v2rayNG-style rule list. Runs on the sing-box core; rules apply top to bottom."
    override val routingRulesEmpty = "No rules yet. Add the first one."
    override val routingRuleAdd = "Add rule"
    override val routingRuleEdit = "Rule"
    override val routingRuleDelete = "Delete rule"
    override val routingRuleName = "Route name"
    override val routingRuleOutbound = "Outbound"
    override val routingRuleDomains = "Domains"
    override val routingRuleIps = "IP / geoip"
    override val routingRuleSource = "Source (IP)"
    override val routingRulePort = "Port"
    override val routingRuleSourcePort = "Source port"
    override val routingRuleNetwork = "Network"
    override val routingRuleNetworkType = "Network type"
    override val netTypeWifi = "Wi-Fi"
    override val netTypeCellular = "Cellular"
    override val netTypeEthernet = "Ethernet"
    override val netTypeOther = "Other"
    override val routingRuleProtocol = "Protocol"
    override val routingRuleClient = "Client (TLS)"
    override val routingRuleMetered = "Metered network"
    override val routingRuleClashMode = "Clash mode"
    override val routingRuleApps = "Apps (packages)"
    override val routingRulePackageRegex = "Package name regex"
    override val routingRuleEnabled = "Enabled"
    override val routingRuleNetworkAny = "Any"
    override val routingOutProxy = "Via proxy"
    override val routingOutDirect = "Direct"
    override val routingOutBlock = "Block"
    override val routingRuleAction = "Routing action"
    override val routingActionRoute = "Route"
    override val routingActionRouteOptions = "Route options"
    override val routingActionSniff = "Sniff"
    override val routingActionResolve = "Resolve"
    override val routingActionHijackDns = "Hijack DNS"
    override val routingActionReject = "Reject"
    override val routingProfiles = "Routing profiles"
    override val routingProfilesSubtitle = "Happ-compatible rules — globally or per location"
    override val routingProfileGlobal = "Global profile"
    override val routingProfileNone = "No profile"
    override val routingProfileGlobalHint = "Applied to every connection unless a location sets its own profile"
    override val routingProfileAdd = "Create profile"
    override val routingProfileImportLink = "Import happ:// link"
    override val routingProfilePasteHint = "happ://routing/add/…"
    override val routingProfileNewName = "New profile"
    override val routingProfileName = "Name"
    override val routingProfileDelete = "Delete profile"
    override val routingProfileShare = "Share happ:// link"
    override val routingProfileGlobalProxy = "All traffic via proxy"
    override val routingProfileGlobalProxyDesc = "Otherwise direct, except the “via proxy” lists"
    override val routingProfileRouteOrder = "Rule order"
    override val routingProfileDomainStrategy = "Domain strategy"
    override val routingExpert = "Expert settings"
    override val routingExpertDesc = "Fine-tune routing separately for Xray and sing-box"
    override val routingExpertInherit = "Default"
    override val routingExpertSniffing = "Domain sniffing"
    override val routingExpertSniffingDesc = "Required for domain:/geosite: rules to match by SNI/Host. Without it .ru rules do nothing."
    override val routingExpertRouteOnly = "Route only (routeOnly)"
    override val routingExpertRouteOnlyDesc = "Detect the domain for routing only, but still dial the original address."
    override val routingExpertResolve = "Resolve domain (resolve)"
    override val routingExpertResolveDesc = "Resolve the domain to an IP so geoip:/ip rules can match."
    override val routingProxySites = "Via proxy: sites"
    override val routingProxyIp = "Via proxy: IPs"
    override val routingDirectSites = "Direct: sites"
    override val routingDirectIp = "Direct: IPs"
    override val routingBlockSites = "Block: sites"
    override val routingBlockIp = "Block: IPs"
    override val routingSelectorsHint = "geosite:ru, domain:vk.com — one per line"
    override val routingIpSelectorsHint = "geoip:ru, asn:62041, 10.0.0.0/8 — one per line"
    override val routingGeoDatabases = "Geo databases (geoip.dat / geosite.dat)"
    override val routingGeoDatabasesDesc = "Needed for geoip:/geosite: selectors on the Xray core. Downloaded from the sources below."
    override val routingGeoUpdate = "Update geo databases"
    override val routingGeoUpdating = "Downloading…"
    override val routingGeoNever = "Not downloaded"
    override val routingGeoipUrl = "geoip.dat URL"
    override val routingGeositeUrl = "geosite.dat URL"
    override val routingProfileSaved = "Profile saved"
    override val routingProfileImported = "Routing profile imported"
    override val routingProfileInvalidLink = "Invalid routing link"
    override val routingProfileEmpty = "No profiles yet"
    override fun routingGeoUpdated(ts: String) = "Updated: $ts"
    override fun routingProfileRuleCount(n: Int) = "$n rules"
    override val locationRoutingProfile = "Routing"
    override val locationRoutingGlobalDefault = "Global"
    override val urlSchemeAddConfig = "ADD CONFIG"
    override val urlSchemeAddSubscription = "ADD SUBSCRIPTION"
    override val urlSchemeControl = "CONTROL"
    override val copy = "Copy"
    override val addConnection = "Add connection"
    override val addConnectionSubtitle = "Subscription or custom location"
    override val scanQr = "Scan QR code"
    override val scanQrSubtitle = "Subscription or olcrtc URI"
    override val pasteLink = "Paste link or URI"
    override val pasteLinkSubtitle = "Subscription, olcrtc or sing-box config"
    override val importFile = "Import from file"
    override val importFileSubtitle = "Subscription, olcrtc or sing-box config"
    override val freeServers = "Free servers"
    override val freeServersSubtitle = "Public server lists — download & filter working"
    override val freeServersLoading = "Downloading and testing free servers…"
    override val freeServersWaitNotice = "Searching and testing servers may take some time, please wait…"
    override val selectAll = "Select all"
    override val deselectAll = "Deselect all"
    override val freeServersDisclaimer = "Public servers expire quickly. It is recommended to periodically clean old ones and add fresh servers."
    override val freeServersSourceNotice = "Servers come from public lists on GitHub and have nothing to do with the YPtun developers — we neither create nor control them. Use at your own risk."
    override val freeServersWarpAll = "Server-side WARP for all"
    override val freeServersWarpAllHint = "Recommended for free servers: traffic leaves through Cloudflare WARP instead of straight from a stranger's server (safer). AmneziaWG for Russian servers, WireGuard for the rest. Use a row's cloud to turn it off."
    override fun addSelectedServers(count: Int) = "Add selected ($count)"
    override fun freeServersImported(working: Int, total: Int) = "Added working servers: $working of $total"
    override fun freeServersProgressText(checked: Int, total: Int, found: Int) = "Tested: $checked of $total (working: $found)"
    override val freeServersStopKeep = "Stop and show"
    override val pingPause = "Pause"
    override val pingResume = "Resume"
    override val pingRestart = "Restart"
    override val pingPausedLabel = "paused"
    override fun pingProgress(done: Int, total: Int, alive: Int) = "Tested: $done of $total · available: $alive"
    override fun etaLeft(sec: Int) = "~" + etaText(sec, "s", "min", "h") + " left"
    override val freeServersContinue = "Continue search"
    override fun freeServersContinueLeft(n: Int) = "Continue search · $n left"
    override val freeServersNothingYet = "No working server found yet"
    override val updateSubscriptionsAction = "Update subscriptions"
    override val updateSubscriptionsSubtitle = "Refresh imported subscription locations"
    override val createCustomLocation = "Create custom location"
    override val createCustomLocationSubtitle = "Enter room, key, provider, and transport"
    override val connectionMode = "Connection Mode"
    override val socks5Proxy = "SOCKS5 Proxy"
    override val securedSocksProxy = "Secured SOCKS proxy"
    override val securedSocksProxySubtitle = "Username and password on a port of your choosing"
    override val securedSocksProxyOff = "Off · 127.0.0.1:8080, no authentication"
    override val setSystemProxyTitle = "System proxy (Proxy mode)"
    override val setSystemProxyOn = "The proxy is set system-wide — browsers and apps use it automatically"
    override val setSystemProxyOff = "System settings are left alone — point only the apps you want at the proxy address"
    override val splitTunneling = "Split Tunneling"
    override val routingBehavior = "Routing Behavior"
    override val appsUsingYptun = "Apps Using YPtun"
    override val bypassedApps = "Bypassed Apps"
    override val search = "Search"
    override val appListSection = "App List"
    override val endpointSection = "Endpoint"
    override val credentialsSection = "Credentials"
    override val applicationLogsTitle = "Application Logs"
    override val updatesTitle = "Updates"
    override fun currentVersion(v: String) = "Current version $v"
    override val checkInterval = "Check Interval"
    override val copyFullConfig = "Copy Full Config"
    override val currentConfig = "Current Config"
    override val subscriptionsSection = "Subscriptions"
    override val noSubscriptions = "No subscriptions"
    override val noSubscriptionsSubtitle = "Imported HTTPS subscriptions will appear here."
    override val listenAddress = "Listen address"
    override val listenAddressRequired = "Listen address is required"
    override val savingRestarts = "Saving restarts the active connection"
    override val unsavedChange = "Unsaved change"
    override val port = "Port"
    override val portRequired = "Port is required"
    override val username = "Username"
    override val password = "Password"
    override val generatedPassword = "Generated password"
    override val passwordRequired = "Password is required"
    override val usernameRequired = "Username is required"
    override val regeneratePassword = "Regenerate password"
    override val save = "Save"
    override val share = "Share"
    override val searchApps = "Search apps"
    override val noApps = "No apps found"
    override val noMatchingApps = "No matching apps"
    override val noAppsHint = "Install launchable apps to configure routing rules."
    override val noMatchHint = "Try another app name or package."
    override val noAppListNeeded = "No app list needed"
    override val everyAppSameRoute = "Every app follows the same TUN route"
    override val lastCheck = "Last check"
    override val notCheckedYet = "Not checked yet"
    override val checkNow = "Check now"
    override val fullTunnel = "Full tunnel"
    override val localSocksProxy = "Local SOCKS5 proxy"
    override val systemVpnInterface = "System VPN interface"
    override val localSocksEndpoint = "Local SOCKS endpoint"
    override val allApps = "All apps"
    override val selectedAppsOnly = "Selected apps only"
    override val bypassSelected = "Bypass selected"
    override val everyAppUsesYptun = "Every app uses YPtun"
    override val chooseAppsUseYptun = "Choose apps that use YPtun"
    override val chooseAppsBypass = "Choose apps that bypass YPtun"
    override fun appsCount(n: Int) = if (n == 1) "1 app" else "$n apps"
    override fun useYptunCount(n: Int) = "${appsCount(n)} use YPtun"
    override fun onlyUseYptunCount(n: Int) = "Only ${appsCount(n)} use YPtun"
    override fun onlyCount(n: Int) = "Only ${appsCount(n)}"
    override fun bypassedCount(n: Int) = "${appsCount(n)} bypassed"
    override fun bypassYptunCount(n: Int) = "${appsCount(n)} bypass YPtun"
    override val allAppsUseYptunStatus = "All apps use YPtun"
    override val noAppsSelectedStatus = "No apps selected"
    override val noAppsBypassStatus = "No apps bypass YPtun"
    override val selectionRequired = "Required"
    override val noBypassedAppsValue = "No bypassed apps"
    override val savedForTunMode = "Saved for TUN mode"
    override val appliesWhenSettingsClose = "Applies when settings closes"
    override val tunModeRoutingRule = "TUN mode routing rule"
    override val bypassRuApps = "Bypass RU apps"
    override val bypassRuOn = "RU bypass on"
    override val ruBypassAccuracy = "Auto-detection may be inaccurate."
    override val ruBypassNoMatches = "No matching installed apps"
    override fun ruBypassMatchedByPackage(n: Int) = "${appsCount(n)} matched by package"
    override val ruBypassNoneSelected = "No RU apps selected"
    override fun ruBypassAlreadySelected(n: Int) = "${appsCount(n)} already selected"
    override fun ruBypassAutoBypassed(n: Int) = "${appsCount(n)} auto-bypassed"
    override fun ruBypassAutoManual(auto: Int, manual: Int) = "$auto auto · $manual manual"
    override val releaseChannelLabel = "Release"
    override fun downloadingAsset(name: String) = "Downloading $name…"
    override fun updateStage(step: Int, total: Int, title: String) = "Step $step of $total: $title"
    override val updateStageDownloadPatch = "Downloading the patch"
    override val updateStageDownloadInstaller = "Downloading the installer"
    override val updateStageApplyPatch = "Applying the patch"
    override val updateStageInstall = "Installing and restarting"
    override val updateStageRestart = "Restarting"
    override fun downloadFailed(error: String) = "Download failed: $error"
    override fun installingAsset(name: String) = "Installing $name"
    override fun hoursShort(n: Int) = if (n == 0) "Never" else "${n}h"
    override val themeColor = "Theme color"
    override val elementColor = "Element color"
    override val textColor = "Text color"
    override val customColorRgb = "Custom color (RGB)"
    override val qrShare = "QR / share"
    override val refresh = "Refresh"
    override val subscriptionWebPage = "Web page"
    override val subscriptionSupport = "Support"
    override val experimental = "Experimental"
    override val experimentalSubtitle = "Telemost cookies and more"
    override val privacy = "Privacy"
    override val privacySubtitle = "What the app sends out"
    override val providerReportTitle = "Report to the subscription provider (ProviderID)"
    override val providerReportSubtitle = "Tell the provider once a day that the subscription is in use"
    override val providerReportDetails = "If a provider adds a providerid header to a subscription (Remnawave and Happ panels do), the app sends a request to check.happ-proxy.com/provider once a day. It carries: the provider ID, the device identifier (HWID), the app ID, the OS and its version, the device model and the app version. Subscriptions work without this report. When off, that request is never sent. Refreshing a subscription still passes device details to the panel: it needs them for its device limit."
    override val experimentalUnlocked = "Experimental settings unlocked"
    override val legacyUi = "Old interface"
    override val legacyUiSubtitle = "The previous look of settings, the home screen and the server screen"
    override val hideSshInstall = "Hide SSH auto-install"
    override val hideSshInstallSubtitle = "Remove the install-on-VPS buttons from the server screen"
    override val hideSessionButton = "Hide the Session button"
    override val hideSessionButtonSubtitle = "Remove the Session button from the home screen"
    override val sessionTitle = "Session"
    override val sessionSubtitleExit = "Outbound connection information"
    override val sessionProvider = "Provider"
    override val sessionCountry = "Country"
    override val sessionCity = "City"
    override val sessionRegion = "Region"
    override val sessionLatitude = "Latitude"
    override val sessionLongitude = "Longitude"
    override val sessionNote = "Your IP address is a unique identifier of your connection to the Internet, like a return address on a letter. The data is requested only when this window is opened."
    override val sessionFailed = "Could not load the data. Check your connection"
    override val sessionShowIngress = "Show more (ingress connection)"
    override val sessionHideIngress = "Hide ingress connection"
    override val sessionIngressTitle = "Ingress connection"
    override val sessionIngressServer = "Server"
    override val sessionIngressPort = "Port"
    override val sessionIngressProtocol = "Protocol"
    override val sessionIngressTransport = "Transport"
    override val sessionIngressWarp = "WARP mode"
    override val sessionIngressNote = "The node your device establishes a connection with first."
    override val speedTestTitle = "Speed test"
    override val speedTestSubtitle = "Check your Internet connection"
    override val speedTestAgain = "Run again"
    override val speedPing = "Ping"
    override val speedDownload = "Download"
    override val speedUpload = "Upload"
    override val speedMbps = "Mbit/s"
    override val speedMs = "ms"
    override val speedTestFailed = "The test failed. Check your connection"
    override val notifSpeed = "Speed in notification"
    override val notifSpeedSubtitle = "Show download ↓ and upload ↑ in the shade"

    override val notifPingTitle = "Ping in notification"

    override val notifPingSubtitle = "On: ping on its own line above the speed. Off: after the server name"

    override val notifPingWord = "Ping"

    override val notifPingSourceTitle = "Ping source"

    override val notifPingSourceLast = "Last one (measured by hand)"

    override val notifPingSourceAuto = "Automatic, through the tunnel"

    override val notifPingIntervalLabel = "Every how many minutes"
    override val speedOnHomeTitle = "Speed on home screen"
    override val speedOnHomeSubtitle = "Show ↓ and ↑ under the selected configuration"
    override val roomsInNotifTitle = "Rooms / servers in notification"
    override val roomsInNotifSubtitle = "Show «connected/total» rooms (olcRTC multi-room) or servers (VK-TURN freeturn multi-server)"
    override val notifySubExpiryTitle = "Notify on subscription expiry"
    override val notifySubExpirySubtitle = "Local notification a few days before the subscription ends."
    override val panelAnnouncementsTitle = "Panel announcements"
    override val panelAnnouncementsSubtitle = "Show a system notification when the panel owner sends an announcement."
    override val vpsAutoInstallTitle = "Auto-install on VPS"
    override val vpsAutoInstallSubtitle = "Deploys the engine onto a VPS."
    override val hideEndpointWhenDescriptionTitle = "Hide IP & protocol when described"
    override val hideEndpointWhenDescriptionSubtitle = "If a location has a description, show it instead of the protocol and IP at the connection point."
    override val twoColumnLayoutTitle = "Two-column config layout"
    override val twoColumnLayoutSubtitle = "Show the configuration list on the home screen as a two-column grid."
    override val showSubscriptionExpiryTitle = "Show subscription expiry"
    override val showSubscriptionExpirySubtitle = "Show \"until dd.mm.yyyy\" under the refresh date"
    override val showSubscriptionDescriptionTitle = "Show subscription description"
    override val showSubscriptionDescriptionSubtitle = "Show the panel's text (announce) under the subscription name"
    override val subscriptionDescriptionLinesTitle = "Subscription description lines"
    override val subscriptionDescriptionLinesUnlimited = "Unlimited"
    override val showSubscriptionIconsTitle = "Show subscription icons"
    override val showSubscriptionIconsSubtitle = "The panel's icon to the left of the subscription name"
    override val subscriptionUserAgentLabel = "Subscription User-Agent"
    override val subscriptionUserAgentSubtitle = "What the app calls itself in requests to the subscription panel. By default there are two requests: the main one as YPtun (clean names and links) and a second as Happ/1.0 (the server's FakeDNS config, and the fallback when a panel refuses YPtun). “Happ” is one request as Happ/1.0. “YPtun” is one request as YPtun, the app never presents as Happ (no FakeDNS from the panel). “v2rayTun” is one request as v2raytun/<platform>."
    override val uaModeBoth = "Happ + YPtun (default)"
    override val uaModeHapp = "Happ"
    override val uaModeYptun = "YPtun"
    override val uaModeV2raytun = "v2rayTun"
    override val sendDeviceInfoTitle = "Send device data to subscriptions"
    override val sendDeviceInfoSubtitle = "HWID, app ID, OS and device model. Off: none of it is sent, but a subscription with a device limit may be refused"
    override val globalEngineLabel = "VLESS engine (global)"
    override val globalEngineSubtitle = "Core for VLESS-like transports when a server's setting is \"Auto\". The per-server choice overrides this. xhttp always uses Xray."
    override val globalEngineAuto = "Auto"
    override val telemostCookiesDescription =
        "Cookies of a signed-in Yandex account (the Cookie header, e.g. " +
            "\"Session_id=…; yandexuid=…\") — for private conferences. A custom core cannot be " +
            "launched as a separate binary on Android, so this feature is built into the stock core."
    override val useTelemostCookies = "Use Telemost cookies"
    override val useTelemostCookiesSubtitle = "Attach cookies when connecting to Telemost"
    override val hideTunTitle = "Hide tun0 interface (root)"
    override val hideTunSubtitle = "Installs a Zygisk module that hides the VPN interface from other apps. Requires root (Magisk) and a reboot."
    override val hideTunDisclaimer = "Warning: this uses root access (su). The software author is NOT liable for any damage, data loss, or harm to your device resulting from root usage."
    override val hideModuleRebootTitle = "Reboot required"
    override val hideModuleRebootMessage = "The hide module is installed. A reboot is required for hiding to take effect. Reboot now?"
    override val rebootNow = "Reboot"
    override val rebootLater = "Later"
    override val hideModuleInstalled = "Hide module installed"
    override val hideModuleActive = "Hiding already active"
    override val hideModuleFailed = "Couldn't install the module (root + Zygisk required)"
    override val hideModuleDisabled = "Hiding disabled (applies after reboot)"
    override val shareHotspotTitle = "Share VPN over hotspot (root)"
    override val shareHotspotSubtitle = "Routes devices connected to your hotspot through the VPN. Turn on the hotspot and connect the VPN. Requires root."
    override val shareHotspotDisclaimer = "Warning: this uses root access (su) and changes routing/iptables rules. The software author is NOT liable for any damage."
    override val rootGranted = "Root access granted"
    override val rootDenied = "Root access denied"
    override val telemostCookieHeader = "Telemost Cookie header"
    override val cookiesLoaded = "Cookies loaded"
    override val cookiesReadFailed = "Couldn't read the file"
    override val loadFromFile = "Load from file (cookies.txt)"
    override val notifConnected = "Connected"
    override fun notifConnectedMode(mode: String) = "$mode Connected"
    override val notifWaitingNetwork = "Waiting for network..."
    override val notifReconnecting = "Reconnecting..."
    override val notifWaitingTransport = "Waiting for transport..."
    override val notifConnecting = "Connecting..."
    override val notifAddLocation = "Add a location first"
    override val notifAddProxy = "Add a proxy first"
    override val notifAddVkLink = "Add a VK call link first"
    override val notifConnectionFailed = "Connection failed"
    override val notifTunnelFailed = "Tunnel failed"
    override val notifVpnTunnelError = "VPN tunnel error"
    override val notifSplitTunnelError = "Split tunneling error"
    override val notifStop = "Stop"
    override val notifVkCaptcha = "VK asks for a captcha — tap to solve"

    override val widgetDisconnected = "Disconnected"
    override val widgetNoLocation = "No server selected"
    override val widgetSettingsTitle = "Widget appearance"
    override val widgetTheme = "Theme"
    override val widgetThemeDark = "Dark"
    override val widgetThemeLight = "Light"
    override val widgetThemeTransparent = "Transparent"
    override val widgetOpacity = "Background opacity"
    override val widgetCorners = "Corner radius"
    override val widgetCornersSmall = "Small"
    override val widgetCornersMedium = "Medium"
    override val widgetCornersRound = "Round"
    override val widgetAccent = "Accent"
    override val widgetShowSpeed = "Show speed"
    override val widgetShowControls = "Auto and ‹ › buttons"
    override val widgetDone = "Done"
    override val vkCaptchaTitle = "VK captcha"
    override fun proxyManualSetup(httpHostPort: String) =
        "No GNOME/KDE to set the system proxy — point your browser at HTTP proxy $httpHostPort"
    override val noFileSelected = "No file selected"
    override val qrImported = "QR imported"
    override val importedFromLink = "Imported from link"
    override val qrNotRecognized = "No QR code found in that image"
    override fun cannotOpenFilePicker(msg: String) = "Cannot open file picker: $msg"
    override val configCopied = "Config copied"
    override val copied = "Copied"
    override val qrTooLarge = "Config is too large for a QR code. Use Copy or Share instead."
    override val shareScanOrCopy = "Scan the QR code or copy the link"
    override val closeAction = "Close"
    override val adminRightsTitle = "Administrator rights"
    override val tunNeedsAdminBody = "Tunnel mode creates a network adapter and rewrites the routing table, which needs administrator rights. YPtun will restart and ask for them. Proxy mode works without them."
    override val restartAsAdmin = "Restart"
    override val otherVpnDetectedTitle = "Another VPN is running"
    override fun otherVpnDetectedBody(names: String) =
        "Another VPN client already seems to be running ($names). It holds the network adapter and can keep this connection from starting. Close it?"
    override val closeOtherVpn = "Close it and connect"
    override val connectAnyway = "Connect anyway"
    override val vkCallLink = "VK call link"
    override fun vkCallLinkBody(name: String) =
        "Paste your VK Calls join link for \"$name\". You can paste several links " +
            "(one per line) to spread the tunnel across calls for more speed."
    override val next = "Next"
    override val later = "Later"
    override val download = "Download"
    override val updateAvailable = "Update available"
    override val sizeUnknown = "Size unknown"
    override val noLogEntries = "No entries"
    override fun logEntriesCount(n: Int) = "$n entries"
    override val locationSettingsTitle = "Location settings"
    override val lockedLocationNotice = "This connection comes from an encrypted subscription: addresses, tokens and keys are hidden and cannot be copied. You can remove it from the list."
    override val settingsSearchHint = "Search settings"
    override val settingsSearchEmpty = "Nothing found"
    override val proxyLinkOrConfig = "Proxy link or config"
    override val proxyLink = "Proxy link"
    override val fieldName = "Name"
    override val locationNamePlaceholder = "Location name"
    override val engineSection = "Engine"
    override val proxySection = "Proxy"
    override val proxySectionSubtitle =
        "Paste a vless/vmess/trojan/ss link, an AmneziaWG config, or a sing-box outbound JSON"
    override val mainProxySection = "Main proxy"
    override val additionalProxySection = "Second proxy"
    override val additionalProxySubtitle =
        "On top of the main: traffic → main proxy → this"
    override val enableAdditionalProxy = "Additional proxy (cascade)"
    override val secondProxySameAsMain =
        "This is the same server as the main proxy — a cascade into itself makes no sense"
    override val enableWarp = "Enable WARP"
    override val warpModeSection = "WARP connection side"
    override val warpModeClient = "Client side"
    override val warpModeServer = "Server side"
    override val warpModeClientSubtitle = "First WARP → then VLESS"
    override val warpModeServerSubtitle = "First VLESS → egress via WARP"
    override val warpProtocolSection = "WARP protocol"
    override val warpProtocolWg = "WireGuard"
    override val warpProtocolAwg = "AmneziaWG"
    override val warpProtocolWgSubtitle = "Plain WireGuard (official Cloudflare registration). Some ISPs' DPI blocks it"
    override val warpProtocolAwgSubtitle = "AmneziaWG with obfuscation — works where WireGuard is blocked"
    override val warpResetConfigButton = "Recreate WARP profile"
    override val warpResetConfigSuccess = "WARP config reset. A fresh profile (port 894, I1) will be created on connect"
    override val freeturnTransportSection = "Freeturn transport"
    override val freeturnTransportSubtitle = "VK TURN relay endpoint and obfuscation"
    override val wireguardSubtitle = "The tunnel sing-box dials through the local freeturn listener"
    override val proxyOverVkturn = "Proxy over VK-TURN (optional)"
    override val proxyOverVkturnSubtitle =
        "Chain a vless/vmess/trojan/ss proxy on top of the WireGuard tunnel"
    override val enableProxy = "Enable proxy"
    override val vkCallLinksSection = "VK call link(s)"
    override val vkCallLinksSubtitle =
        "Personal VK Calls join link (required). Add up to 5 — each extra call " +
            "adds bandwidth (the tunnel is spread across them)."
    override fun vkCallLinkNumbered(n: Int) = "VK call link $n (optional)"
    override val additionalCalls = "Additional calls"
    override val coreSection = "Core"
    override val coreSubtitle = "Auto picks Xray for xhttp, otherwise sing-box"
    override val coreSubtitleXrayOnly = "xhttp — Xray only, sing-box unavailable"
    override val connectionType = "Connection type"
    override val vp8Options = "VP8 options"
    override val vp8OptionsSubtitle = "Fine-tune stream performance"
    override fun subscriptionsUpdatedCount(n: Int) = "Subscriptions updated: $n"
    override val subscriptionsUpdated = "Subscriptions updated"
    override val subscriptionsUpdateFailed = "Couldn't update subscriptions — check your connection"
    override val subscriptionDeleted = "Subscription deleted"
    override val subscriptionsDeleted = "Subscriptions deleted"
    override val configsDeleted = "Configurations deleted"
    override val customLocations = "Custom locations"
    override val addRelaySetup = "Add relay setup"
    override val importHint = "Scan QR, paste URI, or import file"
    override val importedFromClipboard = "Imported from clipboard"
    override val pingOffline = "Offline"
    override val pingOnline = "Online"
    override val pingChecking = "Checking..."
    override val pingVerify = "Click to verify reachability"
    override val connectivityCheck = "Connectivity check"
    override val pingSettings = "Ping"
    override val pingSettingsSubtitle = "Method, threads, timeout, accuracy"
    override val pingMethod = "Ping method"
    override val pingTarget = "Ping target site"
    override val pingTargetHint = "e.g. https://google.com"
    override val savePingResultsTitle = "Save ping results"
    override val savePingResultsSubtitle =
        "Show the last results again when the app is reopened"
    override val showAliveCountTitle = "Reachable server counter"
    override val showAliveCountSubtitle =
        "Show \"live/total\" in the subscription header from the last ping pass"
    override val showPingControlsTitle = "Ping pause and progress"
    override val showPingControlsSubtitle =
        "Show pause/stop buttons while pinging and the \"Tested N of M\" line under the subscription"
    override val appearanceTitle = "Appearance"
    override val appearanceSubtitle = "App icon"
    override val appIconHint = "The home-screen icon changes in a couple of seconds. If your launcher keeps the old one or drops it, add the app to the home screen again."
    override val appIconWithCat = "With the cat"
    override val appIconNoCat = "Without the cat"
    override val appIconNames = listOf("Classic", "Ocean", "Sunset", "Mint", "Violet", "Gold", "Sky", "Neon", "Sun", "Light")
    override val pingTimeoutTitle = "Ping timeout"
    override val pingTimeoutSubtitle = "How long to wait for a server's answer (2–15 s)"
    override val pingPrecisionTitle = "Ping precision"
    override val pingPrecisionSubtitle = "How many times to measure: the best time is shown. A server that does not answer the first time is not re-measured."
    override val pingPrecisionSingle = "Single"
    override val pingPrecisionDouble = "Double"
    override val pingPrecisionTriple = "Triple"
    override fun secondsShort(n: Int) = "${n} s"
    override val freeServersLimitTitle = "Free servers limit"
    override val freeServersLimitSubtitle = "How many servers «Free servers» may take: the first N by source priority. More means a longer check."
    override val freeServersLimitUnlimited = "Unlimited"
    override val freeServersToBackground = "Minimize"
    override val freeServersPagesTitle = "Source: GitHub Page"
    override val freeServersPagesSubtitle = "Take free servers from one combined list (up to 20,000 vless links harvested from GitHub, refreshed hourly). Off — the built-in sources"
    override val pingThreadsTitle = "Ping threads"
    override val pingThreadsSubtitle = "How many locations to probe at once (1–30) — for ping and the Auto button"
    override val pingModeAuto = "Auto"
    override val pingModeTcp = "TCP"
    override val pingModeIcmp = "ICMP"
    override val pingModeProxyGet = "Via proxy GET"
    override val pingModeProxyHead = "Via proxy HEAD"
    override val pingResultLabel = "Ping result"
    override val pingResultTime = "Time"
    override val pingResultIcon = "Icon"
    override val pingResultBoth = "Icon + value"
    override val scanQrTitle = "Scan QR"
    override val readyToScan = "Ready to scan"
    override val subscriptionOrLocationUri = "Subscription or location URI"
    override val cameraPermissionDenied = "Camera permission denied"
    override val cameraUnavailable = "Camera unavailable"
    override val upToDate = "YPtun is up to date"
    override fun latestAlreadyDownloaded(channel: String) = "Latest $channel is already downloaded"
    override fun channelUpdateAvailable(channel: String, version: String) = "$channel update available: $version"
    override fun checkingChannel(channel: String) = "Checking $channel..."
    override val updateServiceUnavailable = "Update service unavailable"
    override val updateCheckFailed = "Update check failed"
    override val allowInstallUpdates = "Allow YPtun to install updates, then tap Download again"
    override val locationQr = "Location QR"
    override val subscriptionQr = "Subscription QR"
    override val subscriptionUpdated = "Subscription updated"
    override val subscriptionNotUpdated = "Subscription not updated"
    override fun subscriptionExpiry(dateTime: String, daysLeft: Long) =
        if (daysLeft < 0) "expired $dateTime" else "until $dateTime"
    override fun subscriptionEvery(hours: Int) = "Updates every ${hours}h"
    override fun subscriptionUpdatedAt(dateTime: String) = "updated $dateTime"
    override fun subscriptionUntil(date: String) = "until $date"
    override val subscriptionExpiringSoon = "Subscription expiring soon"
    override fun subscriptionExpiryFull(dateTime: String, daysLeft: Long) = when {
        daysLeft < 0 -> "expired $dateTime"
        daysLeft == 0L -> "until $dateTime · today"
        else -> "until $dateTime · in $daysLeft days"
    }
    override val updateBannerTitle = "Update available"
    override val updateBannerAction = "Update"
    override val updateManual = "Download from GitHub"
    override val addLocationFirst = "Add a location first"
    override val completeActiveLocationFirst = "Complete active location first"
    override val addValidLocationFirst = "Add a valid location first"
    override val encryptionKey = "Encryption key"
    override val serverHost = "Server host"
    override val transportToRelay = "Transport (to TURN relay)"
    override val modeTunnelPayload = "Mode (tunnel payload)"
    override val obfuscationProfile = "Obfuscation profile"
    override val obfuscationKey = "Obfuscation key"
    override val streamsParallel = "Streams (parallel relays)"
    override val privateKey = "Private key"
    override val peerPublicKey = "Peer public key"
    override val addressField = "Address"
    override val listenPort = "Listen port"
    override val allowedIps = "Allowed IPs"
    override val muxMultiplex = "Mux (multiplex)"
    override val muxProtocol = "Mux protocol"
    override val maxStreamsField = "Max streams"
    override val sniffDestination = "Sniff destination"
    override val tlsFragmentXray = "TLS fragment (anti-DPI, Xray)"
    override val coreAuto = "Auto"
    override fun advancedCoreSettings(core: String) = "Advanced $core settings"
    override val settingsSectionConnection = "CONNECTION"
    override val notificationsSettingsTitle = "Notifications"
    override val notificationsSettingsSubtitle = "Speed and ping in the shade, subscription expiry"
    override val advancedSettingsTitle = "Advanced"
    override val advancedSettingsSubtitle = "VLESS engine, URL schemes, config editing"
    override val aboutTitle = "About"
    override val aboutSubtitle = "updates, log, help"
    override val coreVersionsLabel = "Core versions"
    override val themeSection = "Theme"
    override val startupSection = "Behavior"
    override val alwaysRunAsAdminTitle = "Always run as administrator"
    override val alwaysRunAsAdminSubtitle = "Request UAC at every Windows launch — for TUN, Zapret Root, and ALT tests"
    override val alwaysRunAsAdminActiveSubtitle = "Currently running with administrator rights — will request them on every launch"
    override val alwaysRunAsAdminDeclined = "Administrator prompt cancelled — startup elevation disabled"
    override val homeButtonsSection = "Buttons"
    override val homeListSection = "Configuration list"
    override val homeSubscriptionsSection = "Subscriptions"
    override val listViewTitle = "List view"
    override val listViewSubtitle = "How the home screen and the server list look"
    override val deletionSection = "Deleting"
    override val pingSettingsTitle = "Ping settings"
    override val pingSpeedSection = "Check speed"
    override val menuCleanupSection = "Clean up"
    override val settingsSectionApp = "App"
    override val settingsSectionMore = "More"
    override val notificationVpnSection = "VPN notification"
    override val advancedConfigsSection = "Configs and links"
    override val helpSection = "Help"
    override val deviceSection = "Device"
    override val addTitle = "Add"
    override val addLinkLabel = "Link, key, or config"
    override val addPaste = "Paste"
    override val addLinkHint = "Xray/sing-box JSON, AmneziaWG, OpenVPN .ovpn, or links — one per line"
    override val addButton = "Add"
    override val addFromQr = "QR code"
    override val addFromFile = "From file"
    override val addNoSubscriptionSection = "No subscription?"
    override val addFreeServersSubtitle = "We'll find working ones in public lists"
    override val addManualTitle = "Create manually"
    override val addManualSubtitle = "olcRTC, VK-TURN, Turnable, WireGuard and more"
    override val addDetectedJson = "JSON config"
    override val freeServersHowMany = "How many to check"
    override val freeServersSourceSection = "Source"
    override val freeServersFind = "Find servers"
    override val manualIntro = "Pick what the traffic goes through. The fields for it come next."
    override val manualViaServices = "Through calls and services"
    override val manualOwnServer = "Your own server"
    override val manualLinkNote = "VLESS, VMess, Trojan, Shadowsocks and Hysteria2 are added by link — paste it on the previous screen."
    override val engineStealthName = "olcRTC"
    override val engineStealthDesc = "A tunnel through a video call room: Telemost, Jazz, MTS Link, DION, Kontur Talk, VK Calls, Jitsi"
    override val engineChainName = "olcRTC + proxy"
    override val engineChainDesc = "Your proxy inside the olcRTC tunnel"
    override val engineVkTurnDesc = "WireGuard over VK call TURN servers"
    override val engineOpenFluxDesc = "Through Yandex Docs or a MAX call to your own node"
    override val engineWireguardDesc = "A .conf file or keys by hand"
    override val engineSnolcDesc = "An encrypted TCP tunnel to your own node"
    override val engineMasterDnsDesc = "A tunnel over DNS queries — for when only DNS gets through"
    override val engineStandardName = "Direct proxy"
    override val engineStandardDesc = "VLESS, VMess, Trojan, Shadowsocks — from a link or a subscription"
    override val engineGroupProxy = "Proxy"
    override val engineTypeTitle = "Connection type"
    override val howToConnectSection = "How to connect"
    override val extraProtectionSection = "Extra protection"
    override val warpSubtitle = "Go out to the internet through Cloudflare WARP"
    override val autoInstallTitle = "Install the server on a VPS"
    override val autoInstallText = "We'll connect to your VPS over SSH, install the server and fill in the fields below. All it takes is the IP and the password."
    override val autoInstallButton = "Install on VPS"
    override val autoInstallOrManual = "Or fill in the fields below by hand"
    override val deleteLocationButton = "Delete server"
    override val subscriptionActionRefresh = "Refresh"
    override val subscriptionActionShare = "Share"
    override val subscriptionActionPanel = "Panel"
    override val subscriptionForAllServers = "For every server of the subscription"
    override fun addDetectedMany(n: Int) = "Links: $n"
    override fun addDetectedSubscription(host: String) = if (host.isBlank()) "Subscription" else "Subscription · $host"
    override fun addDetectedKey(proto: String) = "$proto key"
    override fun addDetectedConfig(kind: String) = "$kind config"
    override fun subscriptionExpiresIn(date: String, days: Long) = if (days < 0) "Ended $date" else "Until $date · $days ${if (days == 1L) "day" else "days"} left"
    override fun subscriptionServersCount(total: Int, alive: Int?) = "Servers: $total" + (alive?.let { " · answering $it" } ?: "")
}

object FaStrings : Strings {
    override val languageName = "فارسی"
    override val navConnection = "اتصال"
    override val navSettings = "تنظیمات"
    override val connectionTime = "مدت اتصال"
    override val refreshSubscriptions = "بازآوری اشتراک‌ها"
    override val configurations = "پیکربندی‌ها"
    override val labelSetup = "تنظیم"
    override val labelStop = "توقف"
    override val labelStart = "شروع"
    override val addCustomLocation = "افزودن موقعیت سفارشی"
    override val addSubscription = "افزودن اشتراک"
    override val groupPinToTop = "سنجاق به بالا"
    override val groupUnpinFromTop = "برداشتن سنجاق"
    override val groupSortByPing = "مرتب‌سازی بر اساس پینگ"
    override val groupAutoUpdate = "به‌روزرسانی خودکار"
    override val refreshThisSubscription = "به‌روزرسانی اشتراک"
    override val renameSubscription = "تغییر نام"
    override val renameSubscriptionHint = "نام خالی، نام اصلی را بازمی‌گرداند"
    override val subscriptionLink = "لینک اشتراک"
    override val subscriptionLinkHint = "لینک جدید (http/https). سرورها، نام‌ها و تنظیمات حفظ می‌شوند و اشتراک بلافاصله از آن به‌روز می‌شود."
    override val subscriptionLinkReadOnlyHint = "لینک این اشتراک قابل تغییر نیست"
    override val subscriptionLinkRejected = "لینک پذیرفته نشد: باید آدرس http/https باشد و اشتراک دیگری از آن استفاده نکند"
    override val subscriptionCascadeTitle = "کاسکید برای کل اشتراک"
    override val subscriptionCascadeHint = "لینک پروکسی (vless://‎، vmess://‎، trojan://‎، ss://‎). به‌عنوان پروکسی دوم در همه سرورهای اشتراک نوشته می‌شود و پس از به‌روزرسانی می‌ماند. خالی — حذف"
    override val subscriptionCascadeApply = "اعمال روی همه"
    override val subscriptionCascadeRemove = "حذف کاسکید"
    override val subscriptionCascadeRejected = "کاسکید پذیرفته نشد: لینک پروکسی معتبر لازم است"
    override val subscriptionCopyJson = "کپی JSON اشتراک"
    override val subscriptionJsonCopied = "JSON کپی شد ✓"
    override val subscriptionJsonEmpty = "چیزی برای کپی نیست: سرورهای اشتراک را نمی‌توان به JSON تبدیل کرد"
    override val exitApp = "خروج"
    override val simpleModeShort = "ساده"
    override val simpleModeTunnel = "تونل"
    override val simpleModeProxy = "پروکسی"
    override val simpleModeRuNoAds = "روسیه بدون تبلیغ"
    override val simpleModeRuWithAds = "روسیه با تبلیغ"
    override val simpleModeServersTitle = "سرورها"
    override val freeServersAvailableFmt = "سرورهای فعال موجود: %d"
    override val reorderDone = "انجام شد"
    override val reorderButton = "ترتیب"
    override val zapretTitle = "Zapret (دور زدن DPI)"
    override val zapretSubtitleExists = "مکان قبلاً ساخته شده است (فقط ۱ مکان مجاز است)"
    override val zapretSubtitleFree = "دور زدن محلی رایگان DPI بدون سرور (۱ مکان)"
    override val zapretSubtitleFreeShort = "دور زدن محلی رایگان DPI بدون سرور"
    override val zapretCreatedSnackbar = "مکان Zapret (DPI) ساخته شد"
    override val ownVlessDesc = "سرور VLESS شخصی: لینک را بچسبانید یا فیلدها را دستی پر کنید"
    override val ownHysteria2Desc = "سرور Hysteria 2 شخصی (QUIC): لینک را بچسبانید یا فیلدها را دستی پر کنید"
    override val ownSstpDesc = "سرور SSTP شخصی: لینک را بچسبانید یا فیلدها را دستی پر کنید"
    override val ownNaiveDesc = "سرور Naïve شخصی (HTTPS/QUIC): لینک را بچسبانید یا فیلدها را دستی پر کنید"
    override val panelSectionTitle = "پنل YPtun"
    override val panelInstallTitle = "نصب پنل YPtun"
    override val panelInstallSubtitle = "راه‌اندازی پنل وب مدیریت سرورها و نودها روی VPS شخصی"
    override val lockedVkAutoCallHint = "در صورت ورود به VK، تماس به‌صورت خودکار ایجاد می‌شود (می‌توانید خالی بگذارید)."
    override val lockedVkTeamsOptionalHint = "برای VK Teams اختیاری است (خالی بگذارید یا لینک پشتیبان وارد کنید)."
    override val lockedVkAutoCreateLabel = "ایجاد خودکار تماس VK (هنگام ورود)"
    override val lockedVkAuthModeTitle = "حالت احراز هویت VK (qWDTT)"
    override val lockedAuthAuto = "خودکار"
    override val lockedAuthAccount = "حساب VK"
    override val lockedAuthAnonymous = "ناشناس"
    override val lockedRawModeLabel = "حالت Raw (SOCKS5 بدون WireGuard)"
    override val lockedVideoObfsLabel = "مبهم‌سازی ویدیو (پیش‌فرض صدا)"
    override val lockedTurnTcpLabel = "TURN روی TCP (به‌جای UDP)"
    override val lockedAutoCaptchaLabel = "حل خودکار کپچای VK"
    override val lockedTurnStreamsLabel = "جریان‌های TURN (۰ = خودکار)"
    override val serverRestart = "راه‌اندازی مجدد"
    override val serverUninstallVps = "حذف از VPS"
    override val serverClose = "بستن"
    override val serverCancel = "لغو"
    override val newYearThemeTitle = "تم سال نو"
    override val newYearThemeOn = "روشن (۲۶ دسامبر تا ۱۴ ژانویه)"
    override val newYearThemeOff = "خاموش"
    override val ofInstallTitle = "نصب خودکار نود خروجی OpenFlux"
    override val ofInstallDescFmt = "از طریق SSH به VPS متصل می‌شود، OpenFlux را دانلود می‌کند و نود خروجی را به‌عنوان سرویس systemd اجرا می‌کند (%s)."
    override val ofVpsHostLabel = "IP یا هاست VPS"
    override val ofSshLoginLabel = "نام کاربری SSH"
    override val ofSshPortLabel = "پورت"
    override val ofDirectPortSuffix = "پورت VPS"
    override val ofCupsRoomsSuffix = "اتاق‌ها (خالی = ایجاد خودکار)"
    override val ofLinksSuffix = "لینک‌ها (هر خط یک لینک)"
    override val ofSecretAutoHint = "کلید رمزنگاری (AES-256-GCM) به‌صورت خودکار ساخته و در مکان ذخیره می‌شود."
    override val ofMaxTokenLabel = "توکن MAX نود خروجی"
    override val ofMaxTokenHint = "حساب جداگانه‌ای که کلاینت با آن تماس می‌گیرد. فقط روی VPS ذخیره می‌شود."
    override val ofMailruLinksLabel = "لینک‌های Mail.ru (یک یا چند)"
    override val ofCupsRoomsLabel = "اتاق‌های cups.online (خالی = ایجاد روی VPS)"
    override val ofTelemostLinksLabel = "لینک‌های Telemost (یک یا چند)"
    override val ofYandexDocLinksLabel = "لینک‌های Yandex Doc (یک یا چند)"
    override val ofCupsPlaceholder = "برای ایجاد خودکار خالی بگذارید\nیا لیست / لینک‌ها را بچسبانید"
    override val ofCupsSupportHint = "اگر خالی بگذارید، نود به‌صورت خودکار تعداد اتاق انتخاب‌شده را در interview.cups.online ایجاد کرده و در مکان قرار می‌دهد."
    override val ofMultiLinksSupportHint = "می‌توانید چند لینک را هر کدام در یک خط وارد کنید تا برای سرعت بیشتر ترکیب شوند."
    override val ofCupsCountTitle = "تعداد اتاق‌های cups.online (چنداتاقه)"
    override val ofCupsCustomCountFmt = "تعداد دلخواه اتاق (%s)"
    override val ofNodeModeTitle = "حالت کاری نود"
    override val ofNodeModeL3 = "L3 (سریع، ۳ برابر سرعت)"
    override val ofNodeModeL4 = "L4 (سازگار)"
    override val ofNodeModeL3Hint = "حالت بسته‌ای L3 بسیار سریع‌تر از L4 است و برای چندترانسپورت پیشنهاد می‌شود."
    override val ofNodeModeL4Hint = "حالت جریانی L4 (gVisor) بدون iptables کار می‌کند اما سرعت را محدود می‌کند."
    override val ofInstallError = "خطای نصب"
    override val ofDone = "انجام شد"
    override val ofRunning = "در حال اجرا…"
    override val ofInstallOrUpdate = "نصب / به‌روزرسانی"
    override val edManualSetupFmt = "%s — تنظیم دستی"
    override val edServerAddress = "آدرس سرور"
    override val edPort = "پورت"
    override val edUsername = "نام کاربری"
    override val edPassword = "رمز عبور"
    override val edPasswordAuth = "رمز عبور (auth)"
    override val edSniDefaultHost = "پیش‌فرض همان آدرس سرور"
    override val edAlpnComma = "ALPN (با کاما جدا شود)"
    override val edPortHopping = "پرش پورت (mport / ports)"
    override val edPortHoppingPlaceholder = "مثال: 443,5000-6000"
    override val edObfsType = "نوع مبهم‌سازی (obfs)"
    override val edObfsPlaceholder = "salamander، gecko یا خالی بگذارید"
    override val edObfsPassword = "رمز مبهم‌سازی"
    override val edMinPacketSize = "حداقل اندازه بسته (minPacketSize)"
    override val edMaxPacketSize = "حداکثر اندازه بسته (maxPacketSize)"
    override val edUpMbps = "سرعت آپلود (Mbps)"
    override val edDownMbps = "سرعت دانلود (Mbps)"
    override val edAutoZero = "0 = خودکار"
    override val edAllowInsecureTitle = "اجازه TLS ناامن"
    override val edAllowInsecureSubtitle = "allowInsecure — عدم بررسی گواهی سرور"
    override val edTransport = "ترانسپورت"
    override val edSecurity = "امنیت"
    override val edNaiveQuicSubtitle = "naive+quic:// به‌جای naive+https://"
    override val olcInstallTitle = "نصب olcRTC روی VPS"
    override val olcInstallDescFmt = "از طریق SSH به VPS متصل می‌شود و برای هر اتاق یک پردازش olcRTC اجرا می‌کند (%s). کلید رمزنگاری روی سرور ساخته و ذخیره می‌شود."
    override val olcServiceLabel = "سرویس"
    override val olcTransportLabel = "ترانسپورت"
    override val olcJitsiInstance = "سرور Jitsi"
    override val olcRoomsLabelFmt = "اتاق‌ها (هر خط یک اتاق، تا %s)"
    override val olcServerDns = "DNS سرور"
    override val olcAppliedNote = "\nاتاق‌ها و کلید در مکان ذخیره شدند."
    override val pnTitleFmt = "پنل YPtun (v%s)"
    override val pnDescFmt = "کانتینر Docker پنل YPtun را روی VPS دبیان/اوبونتو راه‌اندازی می‌کند. دانلود هسته‌ها برای نسخه %s با ۱ کلیک در دسترس است."
    override val pnInstalledFmt = "پنل نصب شد (نسخه: %s)."
    override val pnAdminUrlFmt = "آدرس پنل: %s"
    override val pnSshTunnelFmt = "تونل SSH (بدون دامنه):\n%s"
    override val pnCopySsh = "کپی SSH"
    override val pnOpenPanel = "باز کردن پنل"
    override val pnVpsHostLabel = "IP یا دامنه VPS"
    override val pnPanelPort = "پورت پنل"
    override val pnPanelDomainOpt = "دامنه / URL (اختیاری)"
    override val pnAccessTitle = "دسترسی به پنل:"
    override val pnAccessPublic = "با IP / دامنه (0.0.0.0)"
    override val pnAdminUser = "نام کاربری مدیر"
    override val pnAdminPass = "رمز عبور مدیر"
    override val pnInstallBtn = "نصب پنل"
    override val pnInstallingBtn = "در حال نصب…"
    override val pnInstallError = "خطای نصب پنل"
    override val mdnsLbAuto = "تطبیقی"
    override val mdnsLbLowestLatency = "کمترین تأخیر"
    override val mdnsLbRoundRobin = "چرخشی"
    override val mdnsLbWeighted = "وزن‌دار"
    override val mdnsResolversTitle = "DNS-resolverها"
    override val mdnsModeAuto = "خودکار (Smart Pool)"
    override val mdnsModeCustom = "سفارشی / DoT / DoH"
    override val mdnsResolversFieldLabel = "DNS-resolverها (UDP / TCP / DoT / DoH)"
    override val mdnsResolversFieldHint = "با کاما یا خط جدید جدا کنید. از IP، CIDR، tcp://، dot://، https:// و auto پشتیبانی می‌شود."
    override val mdnsSmartPoolTitle = "Smart Pool روی لیست"
    override val mdnsSmartPoolReqHint = "به‌صورت خودکار فعال است: برای DoT / DoH / TCP و «auto» لازم است."
    override val mdnsSmartPoolOptHint = "مسیر تونل را بررسی و از rate-limit جلوگیری می‌کند (برای IP مستقیم VPS خاموش کنید)."
    override val mdnsAutoActiveTitle = "انتخاب خودکار resolverها فعال است (auto)"
    override val mdnsAutoActiveDescFmt = "Smart Pool تا %s سرور DNS فعال را از کاتالوگ داخلی (~5000+ سرور) انتخاب و آزمایش می‌کند."
    override val mdnsAutoActiveNote = "مهم: برای «auto» دامنه تونل باید رکورد NS به VPS شما داشته باشد."
    override val mdnsLbTitle = "توازن بار Smart Pool"
    override val mdnsPoolSizeTitle = "حداکثر resolverهای فعال در استخر"
    override val mdnsCountryLabel = "کشور ترجیحی (ISO، اختیاری)"
    override val mdnsCountryPlaceholder = "RU, DE, NL — یا خالی برای همه"
    override val vkAccountTitle = "حساب VK"
    override val vkAccountSubtitle = "ورود VK برای freeturn، qWDTT و Turnable"
    override val addPasteSubtitle = "لینک‌ها، JSONهای Xray/sing-box، AmneziaWG و OpenVPN .ovpn"
    override val visitSubscriptionPage = "مشاهده صفحه اشتراک"
    override val sshAuthUseKey = "ورود با کلید SSH"
    override val sshPasswordLabel = "رمز SSH"
    override val sshKeyLabel = "کلید خصوصی SSH"
    override val sshKeyPassphraseLabel = "عبارت عبور کلید (در صورت وجود)"
    override val sshKeyLoadFromFile = "بارگذاری از فایل"
    override val telegramProxyTitle = "پروکسی تلگرام"
    override val telegramProxySubtitle = "SOCKS5 پس‌زمینه برای تلگرام. اولین فعال‌سازی به اینترنت نیاز دارد — سپس آدرس را در تنظیمات پروکسی تلگرام وارد کنید (یا «باز کردن تلگرام» را بزنید)."
    override val telegramProxyNotifActive = "پروکسی تلگرام فعال است"
    override val telegramProxyRegionNote = "⚠️ فقط در برخی مناطق (عمدتاً روسیه) و نه روی همهٔ اپراتورها کار می‌کند."
    override val telegramProxyGenerating = "در حال تولید پیکربندی… (به اینترنت نیاز است)"
    override val telegramProxyRunning = "فعال"
    override val telegramProxyError = "خطا"
    override val telegramProxyLogin = "نام کاربری"
    override val telegramProxyPassword = "رمز عبور"
    override val telegramProxyCopyLink = "کپی"
    override val telegramProxyLinkCopied = "لینک کپی شد"
    override val telegramProxyOpen = "باز کردن"
    override val groupDelete = "حذف اشتراک"
    override val delete = "حذف"
    override val cancel = "انصراف"
    override fun selectedCount(count: Int) = "انتخاب‌شده: $count"
    override val deleteSubscriptionTitle = "اشتراک حذف شود؟"
    override fun deleteSubscriptionMessage(count: Int) =
        "همهٔ پیکربندی‌های این اشتراک ($count) حذف خواهند شد."
    override val deleteAllSubscriptionsTitle = "همهٔ اشتراک‌ها حذف شوند؟"
    override val deleteAllSubscriptionsMessage =
        "همهٔ پیکربندی‌های اشتراک‌ها حذف می‌شوند. موقعیت‌های سفارشی حفظ خواهند شد."
    override val deleteAllConfigsTitle = "همهٔ پیکربندی‌ها حذف شوند؟"
    override val deleteLocationTitle = "پیکربندی حذف شود؟"
    override val deleteLocationMessage = "این موقعیت حذف می‌شود. این کار بازگشت‌پذیر نیست."
    override val deleteAllConfigsMessage =
        "همهٔ پیکربندی‌ها و اشتراک‌ها حذف می‌شوند. این کار بازگشت‌ناپذیر است."
    override val menuDeleteAllSubscriptions = "حذف همهٔ اشتراک‌ها"
    override val menuDeleteAllConfigs = "حذف همهٔ پیکربندی‌ها"
    override val menuAutoConnect = "خودکار (سریع‌ترین)"
    override val autoButtonLabel = "خودکار"
    override val autoConnectSearching = "در حال یافتن سریع‌ترین سرور…"
    override val autoConnectNoServers = "سروری آماده نیست"
    override val autoConnectFailed = "اتصال به هیچ سروری ممکن نشد"
    override fun autoConnectConnected(name: String) = "متصل شد: $name"
    override val menuDeleteUnreachable = "حذف موارد در دسترس‌نبودن"
    override val menuDeleteDuplicates = "حذف موارد تکراری"
    override val createFolder = "ساخت گروه"
    override val folderEmpty = "گروه خالی است — با فشار طولانی موقعیت‌ها را اضافه کنید"
    override val folderRename = "تغییر نام"
    override val folderDelete = "حذف گروه"
    override val folderDeleteTitle = "گروه حذف شود؟"
    override val folderDeleteMessage = "گروه حذف می‌شود. موقعیت‌ها و اشتراک‌های آن حذف نمی‌شوند و به فهرست اصلی بازمی‌گردند."
    override val newFolderTitle = "گروه جدید"
    override val folderNameHint = "نام گروه"
    override val moveToFolder = "به گروه"
    override val removeFromFolder = "حذف از گروه‌ها"
    override val chooseFolderTitle = "یک گروه انتخاب کنید"
    override val newFolderOption = "گروه جدید…"
    override val folderCreate = "ساختن"
    override val folderSave = "ذخیره"
    override val deleteUnreachableTitle = "موارد در دسترس‌نبودن حذف شوند؟"
    override val deleteUnreachableMessage =
        "موقعیت‌های سفارشی که در آخرین پینگ در دسترس نبودند حذف می‌شوند. اشتراک‌ها دست‌نخورده می‌مانند."
    override val deleteDuplicatesTitle = "موارد تکراری حذف شوند؟"
    override val deleteDuplicatesMessage =
        "موقعیت‌های سفارشی تکراری با پیکربندی یکسان حذف می‌شوند (یک نسخه باقی می‌ماند). اشتراک‌ها دست‌نخورده می‌مانند."
    override fun unreachableDeleted(count: Int) = "موارد در دسترس‌نبودن حذف‌شده: $count"
    override fun duplicatesDeleted(count: Int) = "موارد تکراری حذف‌شده: $count"
    override val noUnreachableFound = "موقعیت در دسترس‌نبودنی یافت نشد"
    override val noDuplicatesFound = "موردی تکراری یافت نشد"
    override val settings = "تنظیمات"
    override val dynamicTheme = "پوستهٔ پویا"
    override val dynamicThemeOn = "استفاده از رنگ‌های سیستم اندروید"
    override val dynamicThemeOff = "استفاده از رنگ‌های YPtun"
    override val lightTheme = "پوستهٔ روشن"
    override val lightThemeOn = "زمینهٔ سفید، پوستهٔ تیرهٔ سیستم نادیده گرفته می‌شود"
    override val lightThemeOff = "زمینهٔ تیره"
    override val coloredPingTitle = "پینگ رنگی"
    override val coloredPingOn = "سبز (<150ms)، زرد (<300ms)، نارنجی (≥300ms)"
    override val coloredPingOff = "همیشه سبز"
    override val animatedGlowTitle = "پویانمایی موج دکمه"
    override val animatedGlowOn = "اثر موج‌دار در زمان اتصال"
    override val animatedGlowOff = "نور ثابت"
    override val routing = "مسیریابی"
    override val routingSubtitle = "دور زدن LAN/روسیه، مسدودسازی تبلیغات، دامنه‌ها"
    override val trafficSettings = "تنظیمات ترافیک"
    override val trafficSettingsSubtitle = "DNS، چندتکثیری، راهبرد دامنه"
    override val connectionSettings = "تنظیمات اتصال"
    override val connectionSettingsSubtitle = "حالت، پراکسی SOCKS5، مسیریابی هر برنامه"
    override val subscriptionsSharing = "اشتراک‌ها و هم‌رسانی"
    override val updates = "به‌روزرسانی‌ها"
    override val applicationSettings = "تنظیمات برنامه"
    override val applicationSettingsSubtitle = "اتصال خودکار، تأیید حذف"
    override val urlSchemes = "طرح‌های URL"
    override val urlSchemesSubtitle = "ورود و کنترل از طریق پیوند عمیق"
    override val logs = "گزارش‌ها"
    override val logsSubtitle = "عیب‌یابی و برون‌بری"
    override val info = "اطلاعات"
    override fun domainStrategyName(v: String) = when (v) {
        "prefer_ipv4" -> "ترجیح IPv4"
        "prefer_ipv6" -> "ترجیح IPv6"
        "ipv4_only" -> "فقط IPv4"
        "ipv6_only" -> "فقط IPv6"
        else -> v
    }
    override fun version(v: String) = "نسخه: $v"
    override fun xrayVersion(v: String) = "Xray: $v"
    override fun singboxVersion(v: String) = "sing-box: $v"
    override fun vkturnVersion(v: String) = "VK-TURN (freeturn): $v"
    override fun wdttVersion(v: String) = "VK-TURN (WDTT): $v"
    override fun awgVersion(v: String) = "AmneziaWG: $v"
    override fun olcrtcVersion(v: String) = "OLCRTC: $v"
    override fun hwid(v: String) = "HWID: $v"
    override val community = "انجمن"
    override val termsOfUse = "شرایط استفاده"
    override val howToConnect = "چگونه متصل شویم؟"
    override val featuresGuideTitle = "اطلاعات امکانات و تنظیمات برنامه"
    override val featuresGuideSubtitle = "توضیح کامل تمام تنظیمات در GitHub"
    override val donate = "حمایت از پروژه"
    override val donateSubtitle = "USDT · TON · GRAM — برای کپی آدرس ضربه بزنید"
    override val donateAddressCopied = "آدرس کیف پول کپی شد"
    override val supportProjectThanks = "این پروژه با حمایت شما زنده است — سپاس!"
    override val supportCrypto = "ارز دیجیتال"
    override val supportDonationAlertsHint = "کارت و SBP · برای روسیه"
    override val supportVpnSub = "اشتراک VPN از توسعه‌دهنده"
    override val supportVpnSubHint = "VPN را از سازنده بخرید و از پروژه حمایت کنید · تلگرام @quofortpostbot"
    override val supportGithubStar = "ستاره‌ی GitHub بدهید"
    override val supportGithubStarHint = "راهی رایگان برای کمک به پروژه"
    override val autoConnectTitle = "اتصال خودکار هنگام اجرا"
    override val autoConnectSubtitle = "هنگام باز شدن برنامه به پیکربندی انتخاب‌شده متصل شود"
    override val showAutoButtonTitle = "دکمه «خودکار» در خانه"
    override val showAutoButtonSubtitle = "دکمه گرد کنار دکمه اتصال — همه سرورها را پینگ می‌کند و به سریع‌ترین وصل می‌شود"
    override val showGroupAutoPickTitle = "دکمه سریع‌ترین سرور در اشتراک‌ها و گروه‌ها"
    override val showGroupAutoPickSubtitle = "دکمه کنار اشتراک، پوشه یا فهرست سفارشی — سرورهای آن را پینگ می‌کند و به سریع‌ترین وصل می‌شود"
    override val energySaverTitle = "حالت صرفه‌جویی در انرژی"
    override val energySaverSubtitle = "مصرف باتری کمتر: بررسی‌های کمتر اتصال، بدون گزارش. ممکن است بازیابی خودکار را کند کند؛ در اتصال بعدی اعمال می‌شود"
    override val batteryOptTitle = "غیرفعال‌کردن بهینه‌سازی باتری"
    override val batteryOptSubtitle = "تا VPN در پس‌زمینه طی ساعت‌های بی‌کاری قطع نشود. تنظیمات سیستم را باز می‌کند"
    override val batteryOptDone = "بهینه‌سازی باتری قبلاً غیرفعال شده ✓"
    override val confirmDeleteTitle = "تأیید حذف"
    override val confirmDeleteSubtitle = "پیش از حذف اشتراک‌ها و پیکربندی‌ها پرسیده شود"
    override val allowConfigEditingTitle = "اجازهٔ ویرایش پیکربندی‌ها"
    override val allowConfigEditingSubtitle = "ویرایشگر موقعیت همهٔ پارامترهای پیکربندی را برای تنظیم دقیق نشان می‌دهد (AmneziaWG: ‏Jc، Jmin، Jmax، S1–S4، H1–H4، I1–I5 و بیشتر). مقدار نادرست تونل را خراب می‌کند"
    override val shareUniversalLinkTitle = "پیوند جهانی هنگام اشتراک‌گذاری"
    override val shareUniversalLinkSubtitle = "روشن: پیوند yptun:// شامل کل موقعیت (موتور، پروکسی، تنظیمات). خاموش: پیوند پروتکل مشخص (vless://، freeturn:// و…)؛ OpenFlux، Snolc و MasterDNS پیوند مخصوص ندارند و yptun:// می‌دهند"
    override val awgTuningTitle = "AmneziaWG: تنظیم دقیق"
    override val awgTuningHint = "مقادیر باید با سرور یکی باشند. فیلد خالی یعنی پارامتر تنظیم نشده. تغییرات هنگام ذخیرهٔ موقعیت اعمال می‌شوند"
    override val wgProtocolTitle = "پروتکل"
    override val wgLoadFile = "بارگذاری فایل پیکربندی AWG/WG"
    override val wgLoaded = "پیکربندی بارگذاری شد"
    override val wgReplaceFile = "جایگزینی فایل پیکربندی"
    override val wgMissingPrefix = "کم است: "
    override val wgConnectionTitle = "اتصال (کلیدها، آدرس‌ها، همتا)"
    override val language = "زبان"
    override val dns = "DNS"
    override val remoteDnsLabel = "DNS راه‌دور (از طریق پراکسی)"
    override val remoteDns2Label = "DNS راه‌دور دوم (اختیاری)"
    override val directDnsLabel = "DNS مستقیم (راه‌انداز)"
    override val dnsFormatsHint = "IP ساده یا DoH/DoT/DoQ: https://dns.google/dns-query ، tls://1.1.1.1 ، quic://dns.adguard-dns.com"
    override val domainStrategy = "راهبرد دامنه"
    override val multiplexing = "چندتکثیری (Multiplexing)"
    override val useMux = "استفاده از Mux"
    override val useMuxSubtitle = "سریع‌تر، اما ممکن است پایداری اتصال را کاهش دهد"
    override val muxMaxConnections = "حداکثر اتصال‌ها (۱ تا ۶۴)"
    override val fragmentation = "تکه‌تکه‌سازی (Xray)"
    override val useFragment = "فعال‌سازی تکه‌تکه‌سازی"
    override val useFragmentSubtitle = "بسته‌های TLS را برای دور زدن DPI تکه‌تکه می‌کند. به هستهٔ Xray نیاز دارد."
    override val fragmentPackets = "بسته‌ها (tlshello یا ۱-۳)"
    override val fragmentLength = "طول (مثلاً ۵۰-۱۰۰)"
    override val fragmentInterval = "بازه، میلی‌ثانیه (مثلاً ۱۰-۲۰)"
    override val mtuLabel = "MTU (۱۲۸۰ تا ۹۰۰۰)"
    override val blockRuDomains = "مسدودسازی دامنه‌های روسیه"
    override val blockRuDomainsSubtitle = "فهرست داخلی دامنه‌های روسیه ← 0.0.0.0. به هستهٔ Xray نیاز دارد."
    override val fakeDnsTitle = "FakeDNS"
    override val fakeDnsSubtitle = "پاسخ‌های DNS را با IPهای ساختگی جایگزین می‌کند — برنامه‌ها نشانی واقعی را نمی‌بینند و دامنه پشت پراکسی حل می‌شود. پیکربندی اشتراک با fakedns خودش بدون تغییر استفاده می‌شود."
    override val saveAndApply = "ذخیره و اعمال"
    override val routingTitle = "مسیریابی و قواعد"
    override val bypassLan = "دور زدن LAN"
    override val bypassLanSubtitle = "نشانی‌های محلی/خصوصی مستقیم می‌روند"
    override val showSystemApps = "برنامه‌های سیستمی"
    override val bypassRussia = "دور زدن روسیه"
    override val bypassRussiaSubtitle = "سایت‌ها و IPهای روسیه مستقیم می‌روند (geoip + geosite)"
    override val bypassChina = "دور زدن چین"
    override val bypassChinaSubtitle = "سایت‌ها و IPهای چین مستقیم می‌روند (AliDNS + geoip + geosite)"
    override val blockAds = "مسدودسازی تبلیغات"
    override val blockAdsSubtitle = "رد کردن دامنه‌های تبلیغاتی/ردیاب"
    override val directDomains = "دامنه‌های مستقیم"
    override val blockedDomains = "دامنه‌های مسدود"
    override val domainsPlaceholder = "example.com، هر کدام در یک خط"
    override val presets = "پیش‌تنظیم‌ها"
    override val presetRuDirect = "روسیه مستقیم"
    override val presetCnDirect = "چین مستقیم"
    override val presetIrDirect = "ایران مستقیم"
    override val presetAdsBlock = "مسدودسازی تبلیغات"
    override val presetRuAds = "روسیه + بدون تبلیغات"
    override val presetAllVpn = "همه از طریق VPN"
    override val presetReset = "بازنشانی"
    override val sbRoutingAdvanced = "مسیریابی sing-box (پیشرفته)"
    override val sbRoutingAdvancedDesc =
        "JSON خام sing-box. پیش از کلیدهای بالا اجرا می‌شود. " +
            "نمونهٔ قواعد: [{\"domain_suffix\":[\"openai.com\"],\"outbound\":\"direct\"}]"
    override val sbRouteRulesLabel = "route.rules (آرایهٔ JSON)"
    override val sbRuleSetLabel = "rule_set (آرایهٔ JSON)"
    override val sbInvalidJsonArray = "آرایهٔ JSON نامعتبر"
    override val routingTabSimple = "ساده"
    override val routingTabRules = "قوانین"
    override val routingTabHapp = "پروفایل‌ها"
    override val routingShareAllButton = "ورود / خروج همهٔ تنظیمات"
    override val routingShareAllTitle = "تنظیمات مسیریابی"
    override val routingShareAllDesc = "همهٔ پروفایل‌ها را با یک پیوند yptun://routing کپی کنید یا برای ورود، پیوند را بچسبانید."
    override val routingExportCopy = "کپی پیوند"
    override val routingImportPaste = "پیوند yptun://routing را بچسبانید"
    override val routingImportApply = "ورود"
    override val routingImportInvalid = "پیوند نامعتبر"
    override val routingRulesTitle = "قوانین مسیریابی"
    override val routingRulesDesc = "فهرست قوانین سفارشی به سبک v2rayNG. روی هستهٔ sing-box کار می‌کند؛ قوانین از بالا به پایین اعمال می‌شوند."
    override val routingRulesEmpty = "هنوز قانونی نیست. اولین را اضافه کنید."
    override val routingRuleAdd = "افزودن قانون"
    override val routingRuleEdit = "قانون"
    override val routingRuleDelete = "حذف قانون"
    override val routingRuleName = "نام مسیر"
    override val routingRuleOutbound = "خروجی"
    override val routingRuleDomains = "دامنه‌ها"
    override val routingRuleIps = "IP / geoip"
    override val routingRuleSource = "مبدأ (IP)"
    override val routingRulePort = "درگاه"
    override val routingRuleSourcePort = "درگاه مبدأ"
    override val routingRuleNetwork = "شبکه"
    override val routingRuleNetworkType = "نوع شبکه"
    override val netTypeWifi = "Wi-Fi"
    override val netTypeCellular = "سلولی"
    override val netTypeEthernet = "اترنت"
    override val netTypeOther = "دیگر"
    override val routingRuleProtocol = "پروتکل"
    override val routingRuleClient = "کلاینت (TLS)"
    override val routingRuleMetered = "شبکهٔ پولی"
    override val routingRuleClashMode = "حالت Clash"
    override val routingRuleApps = "برنامه‌ها (بسته‌ها)"
    override val routingRulePackageRegex = "عبارت منظم نام بسته"
    override val routingRuleEnabled = "فعال"
    override val routingRuleNetworkAny = "هر کدام"
    override val routingOutProxy = "از طریق پراکسی"
    override val routingOutDirect = "مستقیم"
    override val routingOutBlock = "مسدود کردن"
    override val routingRuleAction = "اقدام مسیریابی"
    override val routingActionRoute = "مسیر"
    override val routingActionRouteOptions = "گزینه‌های مسیر"
    override val routingActionSniff = "شناسایی"
    override val routingActionResolve = "تفکیک"
    override val routingActionHijackDns = "ربودن DNS"
    override val routingActionReject = "رد کردن"
    override val routingProfiles = "نمایه‌های مسیریابی"
    override val routingProfilesSubtitle = "قواعد سازگار با Happ — سراسری یا برای هر موقعیت"
    override val routingProfileGlobal = "نمایهٔ سراسری"
    override val routingProfileNone = "بدون نمایه"
    override val routingProfileGlobalHint = "برای همهٔ اتصال‌ها اعمال می‌شود مگر موقعیت نمایهٔ خود را داشته باشد"
    override val routingProfileAdd = "ساخت نمایه"
    override val routingPresets = "پیش‌تنظیم‌ها"
    override val routingPresetChina = "چین مستقیم"
    override val routingPresetChinaDesc = "سایت‌ها و IPهای چین مستقیم، بقیه از طریق پراکسی"
    override val routingPresetIran = "ایران مستقیم"
    override val routingPresetIranDesc = "سایت‌ها و IPهای ایران مستقیم، بقیه از طریق پراکسی"
    override val routingProfileDnsHint = "DNS این نمایه (خالی — مطابق تنظیمات ترافیک)"
    override val routingProfileImportLink = "درون‌ریزی پیوند ‎happ://"
    override val routingProfilePasteHint = "happ://routing/add/…"
    override val routingProfileNewName = "نمایهٔ جدید"
    override val routingProfileName = "نام"
    override val routingProfileDelete = "حذف نمایه"
    override val routingProfileShare = "اشتراک پیوند ‎happ://"
    override val routingProfileGlobalProxy = "همهٔ ترافیک از پراکسی"
    override val routingProfileGlobalProxyDesc = "در غیر این صورت مستقیم، به‌جز فهرست‌های «از پراکسی»"
    override val routingProfileRouteOrder = "ترتیب قواعد"
    override val routingProfileDomainStrategy = "راهبرد دامنه"
    override val routingExpert = "تنظیمات پیشرفته"
    override val routingExpertDesc = "تنظیم دقیق مسیریابی جداگانه برای Xray و sing-box"
    override val routingExpertInherit = "پیش‌فرض"
    override val routingExpertSniffing = "تشخیص دامنه (sniffing)"
    override val routingExpertSniffingDesc = "برای تطبیق قواعد domain:/geosite: با SNI/Host لازم است."
    override val routingExpertRouteOnly = "فقط مسیریابی (routeOnly)"
    override val routingExpertRouteOnlyDesc = "دامنه فقط برای مسیریابی تشخیص داده شود، اتصال به نشانی اصلی."
    override val routingExpertResolve = "تبدیل دامنه (resolve)"
    override val routingExpertResolveDesc = "دامنه به IP تبدیل شود تا قواعد geoip:/ip اعمال شوند."
    override val routingProxySites = "از پراکسی: سایت‌ها"
    override val routingProxyIp = "از پراکسی: IP"
    override val routingDirectSites = "مستقیم: سایت‌ها"
    override val routingDirectIp = "مستقیم: IP"
    override val routingBlockSites = "مسدود: سایت‌ها"
    override val routingBlockIp = "مسدود: IP"
    override val routingSelectorsHint = "geosite:ru, domain:vk.com — هر کدام در یک خط"
    override val routingIpSelectorsHint = "geoip:ru, asn:62041, 10.0.0.0/8 — هر کدام در یک خط"
    override val routingGeoDatabases = "پایگاه‌های جغرافیایی (geoip.dat / geosite.dat)"
    override val routingGeoDatabasesDesc = "برای گزینشگرهای geoip:/geosite: روی هستهٔ Xray لازم است. از منابع زیر دانلود می‌شود."
    override val routingGeoUpdate = "به‌روزرسانی پایگاه‌های جغرافیایی"
    override val routingGeoUpdating = "در حال دانلود…"
    override val routingGeoNever = "دانلود نشده"
    override val routingGeoipUrl = "نشانی geoip.dat"
    override val routingGeositeUrl = "نشانی geosite.dat"
    override val routingProfileSaved = "نمایه ذخیره شد"
    override val routingProfileImported = "نمایهٔ مسیریابی درون‌ریزی شد"
    override val routingProfileInvalidLink = "پیوند مسیریابی نامعتبر"
    override val routingProfileEmpty = "هنوز نمایه‌ای نیست"
    override fun routingGeoUpdated(ts: String) = "به‌روزرسانی: $ts"
    override fun routingProfileRuleCount(n: Int) = "$n قاعده"
    override val locationRoutingProfile = "مسیریابی"
    override val locationRoutingGlobalDefault = "سراسری"
    override val urlSchemeAddConfig = "افزودن پیکربندی"
    override val urlSchemeAddSubscription = "افزودن اشتراک"
    override val urlSchemeControl = "کنترل"
    override val copy = "رونوشت"
    override val addConnection = "افزودن اتصال"
    override val addConnectionSubtitle = "اشتراک یا موقعیت سفارشی"
    override val scanQr = "پویش کد QR"
    override val scanQrSubtitle = "اشتراک یا نشانی olcrtc"
    override val pasteLink = "چسباندن پیوند یا URI"
    override val pasteLinkSubtitle = "اشتراک، olcrtc یا پیکربندی sing-box"
    override val importFile = "ورود از پرونده"
    override val importFileSubtitle = "اشتراک، olcrtc یا پیکربندی sing-box"
    override val freeServers = "سرورهای رایگان"
    override val freeServersSubtitle = "فهرست‌های عمومی سرور — دریافت و غربال سرورها"
    override val freeServersLoading = "در حال بارگیری و آزمایش سرورهای رایگان…"
    override val freeServersWaitNotice = "جستجو و آزمایش سرورها ممکن است مدتی طول بکشد، لطفاً شکیبا باشید…"
    override val selectAll = "انتخاب همه"
    override val deselectAll = "لغو انتخاب همه"
    override val freeServersDisclaimer = "سرورهای عمومی سریعاً منقضی می‌شوند. توصیه می‌شود سرورهای قدیمی را پاک کرده و سرورهای جدید اضافه کنید."
    override val freeServersSourceNotice = "این سرورها از فهرست‌های عمومی GitHub گرفته می‌شوند و ارتباطی با توسعه‌دهندگان YPtun ندارند — ما آن‌ها را نمی‌سازیم و کنترل نمی‌کنیم. با مسئولیت خودتان استفاده کنید."
    override val freeServersWarpAll = "WARP سمت سرور برای همه"
    override val freeServersWarpAllHint = "برای سرورهای رایگان توصیه می‌شود: ترافیک از طریق Cloudflare WARP خارج می‌شود، نه مستقیم از سرور یک غریبه (امن‌تر). AmneziaWG برای سرورهای روسیه، WireGuard برای بقیه. با ابر کنار هر سرور خاموش می‌شود."
    override fun addSelectedServers(count: Int) = "افزودن موارد انتخاب‌شده ($count)"
    override fun freeServersImported(working: Int, total: Int) = "سرورهای فعال افزوده شد: $working از $total"
    override fun freeServersProgressText(checked: Int, total: Int, found: Int) = "بررسی شد: $checked از $total (فعال: $found)"
    override val freeServersStopKeep = "توقف و نمایش"
    override val pingPause = "مکث"
    override val pingResume = "ادامه"
    override val pingRestart = "از نو"
    override val pingPausedLabel = "متوقف"
    override fun pingProgress(done: Int, total: Int, alive: Int) = "بررسی شد: $done از $total · در دسترس: $alive"
    override fun etaLeft(sec: Int) = "حدود " + etaText(sec, "ثانیه", "دقیقه", "ساعت") + " مانده"
    override val freeServersContinue = "ادامه جستجو"
    override fun freeServersContinueLeft(n: Int) = "ادامه جستجو · $n مانده"
    override val freeServersNothingYet = "هنوز سرور فعالی پیدا نشده است"
    override val updateSubscriptionsAction = "به‌روزرسانی اشتراک‌ها"
    override val updateSubscriptionsSubtitle = "بازآوری موقعیت‌های اشتراک‌های واردشده"
    override val createCustomLocation = "ساخت موقعیت سفارشی"
    override val createCustomLocationSubtitle = "اتاق، کلید، ارائه‌دهنده و حامل"
    override val connectionMode = "حالت اتصال"
    override val socks5Proxy = "پراکسی SOCKS5"
    override val securedSocksProxy = "پراکسی SOCKS محافظت‌شده"
    override val securedSocksProxySubtitle = "نام کاربری و رمز عبور روی پورت دلخواه"
    override val securedSocksProxyOff = "خاموش · 127.0.0.1:8080 بدون احراز هویت"
    override val setSystemProxyTitle = "پروکسی سیستمی (حالت Proxy)"
    override val setSystemProxyOn = "پروکسی در کل سیستم تنظیم می‌شود — مرورگرها و برنامه‌ها خودکار از آن استفاده می‌کنند"
    override val setSystemProxyOff = "تنظیمات سیستم دست‌نخورده می‌ماند — آدرس پروکسی را فقط در برنامه‌های دلخواه وارد کنید"
    override val splitTunneling = "تونل‌سازی تفکیکی"
    override val routingBehavior = "رفتار مسیریابی"
    override val appsUsingYptun = "برنامه‌های استفاده‌کننده از YPtun"
    override val bypassedApps = "برنامه‌های دور زده‌شده"
    override val search = "جستجو"
    override val appListSection = "فهرست برنامه‌ها"
    override val endpointSection = "نقطهٔ پایانی"
    override val credentialsSection = "اعتبارنامه‌ها"
    override val applicationLogsTitle = "گزارش‌های برنامه"
    override val updatesTitle = "به‌روزرسانی‌ها"
    override fun currentVersion(v: String) = "نسخهٔ کنونی $v"
    override val checkInterval = "بازهٔ بررسی"
    override val copyFullConfig = "رونوشت پیکربندی کامل"
    override val currentConfig = "پیکربندی کنونی"
    override val subscriptionsSection = "اشتراک‌ها"
    override val noSubscriptions = "اشتراکی نیست"
    override val noSubscriptionsSubtitle = "اشتراک‌های HTTPS واردشده اینجا نمایش داده می‌شوند."
    override val listenAddress = "نشانی شنود"
    override val listenAddressRequired = "نشانی شنود الزامی است"
    override val savingRestarts = "ذخیره‌سازی اتصال فعال را راه‌اندازی مجدد می‌کند"
    override val unsavedChange = "تغییر ذخیره‌نشده"
    override val port = "درگاه"
    override val portRequired = "درگاه الزامی است"
    override val username = "نام کاربری"
    override val password = "گذرواژه"
    override val generatedPassword = "گذرواژهٔ تولیدشده"
    override val passwordRequired = "گذرواژه الزامی است"
    override val usernameRequired = "نام کاربری الزامی است"
    override val regeneratePassword = "تولید مجدد گذرواژه"
    override val save = "ذخیره"
    override val share = "هم‌رسانی"
    override val searchApps = "جستجوی برنامه‌ها"
    override val noApps = "برنامه‌ای یافت نشد"
    override val noMatchingApps = "برنامهٔ همخوانی یافت نشد"
    override val noAppsHint = "برنامه‌های قابل‌اجرا را نصب کنید تا قواعد مسیریابی را تنظیم کنید."
    override val noMatchHint = "نام یا بستهٔ دیگری را امتحان کنید."
    override val noAppListNeeded = "نیازی به فهرست برنامه‌ها نیست"
    override val everyAppSameRoute = "همهٔ برنامه‌ها از یک مسیر TUN پیروی می‌کنند"
    override val lastCheck = "آخرین بررسی"
    override val notCheckedYet = "هنوز بررسی نشده"
    override val checkNow = "همین حالا بررسی کن"
    override val fullTunnel = "تونل کامل"
    override val localSocksProxy = "پراکسی محلی SOCKS5"
    override val systemVpnInterface = "رابط VPN سیستمی"
    override val localSocksEndpoint = "نقطهٔ پایانی محلی SOCKS"
    override val allApps = "همهٔ برنامه‌ها"
    override val selectedAppsOnly = "فقط برنامه‌های انتخاب‌شده"
    override val bypassSelected = "دور زدن انتخاب‌شده‌ها"
    override val everyAppUsesYptun = "همهٔ برنامه‌ها از YPtun استفاده می‌کنند"
    override val chooseAppsUseYptun = "برنامه‌هایی را که از YPtun استفاده می‌کنند انتخاب کنید"
    override val chooseAppsBypass = "برنامه‌هایی را که YPtun را دور می‌زنند انتخاب کنید"
    override fun appsCount(n: Int) = if (n == 1) "۱ برنامه" else "$n برنامه"
    override fun useYptunCount(n: Int) = "${appsCount(n)} از YPtun استفاده می‌کنند"
    override fun onlyUseYptunCount(n: Int) = "فقط ${appsCount(n)} از YPtun استفاده می‌کنند"
    override fun onlyCount(n: Int) = "فقط ${appsCount(n)}"
    override fun bypassedCount(n: Int) = "${appsCount(n)} دور زده‌شده"
    override fun bypassYptunCount(n: Int) = "${appsCount(n)} YPtun را دور می‌زنند"
    override val allAppsUseYptunStatus = "همهٔ برنامه‌ها از YPtun استفاده می‌کنند"
    override val noAppsSelectedStatus = "هیچ برنامه‌ای انتخاب نشده"
    override val noAppsBypassStatus = "هیچ برنامه‌ای YPtun را دور نمی‌زند"
    override val selectionRequired = "الزامی"
    override val noBypassedAppsValue = "هیچ برنامهٔ دور زده‌شده‌ای نیست"
    override val savedForTunMode = "برای حالت TUN ذخیره شد"
    override val appliesWhenSettingsClose = "هنگام بستن تنظیمات اعمال می‌شود"
    override val tunModeRoutingRule = "قانون مسیریابی حالت TUN"
    override val bypassRuApps = "دور زدن برنامه‌های روسی"
    override val bypassRuOn = "دور زدن روسی روشن"
    override val ruBypassAccuracy = "تشخیص خودکار ممکن است دقیق نباشد."
    override val ruBypassNoMatches = "برنامهٔ نصب‌شدهٔ منطبقی یافت نشد"
    override fun ruBypassMatchedByPackage(n: Int) = "${appsCount(n)} بر اساس بسته"
    override val ruBypassNoneSelected = "هیچ برنامهٔ روسی انتخاب نشده"
    override fun ruBypassAlreadySelected(n: Int) = "${appsCount(n)} از قبل انتخاب شده"
    override fun ruBypassAutoBypassed(n: Int) = "${appsCount(n)} دور زدن خودکار"
    override fun ruBypassAutoManual(auto: Int, manual: Int) = "$auto خودکار · $manual دستی"
    override val releaseChannelLabel = "نسخه"
    override fun downloadingAsset(name: String) = "در حال دانلود $name…"
    override fun updateStage(step: Int, total: Int, title: String) = "مرحله $step از $total: $title"
    override val updateStageDownloadPatch = "دانلود وصله"
    override val updateStageDownloadInstaller = "دانلود نصب‌کننده"
    override val updateStageApplyPatch = "اعمال وصله"
    override val updateStageInstall = "نصب و راه‌اندازی مجدد"
    override val updateStageRestart = "راه‌اندازی مجدد"
    override fun downloadFailed(error: String) = "دانلود ناموفق بود: $error"
    override fun installingAsset(name: String) = "در حال نصب $name"
    override fun hoursShort(n: Int) = if (n == 0) "هرگز" else "$n ساعت"
    override val themeColor = "رنگ پوسته"
    override val elementColor = "رنگ عناصر"
    override val textColor = "رنگ متن"
    override val customColorRgb = "رنگ سفارشی (RGB)"
    override val qrShare = "QR / هم‌رسانی"
    override val refresh = "بازآوری"
    override val subscriptionWebPage = "صفحه"
    override val subscriptionSupport = "پشتیبانی"
    override val hideTunTitle = "پنهان‌کردن رابط tun0 (روت)"
    override val hideTunSubtitle = "یک ماژول Zygisk نصب می‌کند که رابط VPN را از سایر برنامه‌ها پنهان می‌کند. نیازمند روت (Magisk) و ری‌استارت."
    override val hideTunDisclaimer = "هشدار: این قابلیت از دسترسی روت (su) استفاده می‌کند. سازندهٔ نرم‌افزار مسئولیتی در قبال آسیب، از دست رفتن داده یا خرابی دستگاه ناشی از استفاده از روت ندارد."
    override val hideModuleRebootTitle = "نیاز به راه‌اندازی مجدد"
    override val hideModuleRebootMessage = "ماژول مخفی‌سازی نصب شد. برای فعال‌شدن مخفی‌سازی باید دستگاه را ری‌استارت کنید. اکنون ری‌استارت شود؟"
    override val rebootNow = "ری‌استارت"
    override val rebootLater = "بعداً"
    override val hideModuleInstalled = "ماژول مخفی‌سازی نصب شد"
    override val hideModuleActive = "مخفی‌سازی از قبل فعال است"
    override val hideModuleFailed = "نصب ماژول ناموفق بود (نیازمند روت و Zygisk)"
    override val hideModuleDisabled = "مخفی‌سازی غیرفعال شد (پس از ری‌استارت اعمال می‌شود)"
    override val shareHotspotTitle = "اشتراک VPN روی هات‌اسپات (روت)"
    override val shareHotspotSubtitle = "ترافیک دستگاه‌های متصل به هات‌اسپات شما را از طریق VPN عبور می‌دهد. هات‌اسپات را روشن و به VPN متصل شوید. نیازمند روت."
    override val shareHotspotDisclaimer = "هشدار: این قابلیت از دسترسی روت (su) و تغییر قوانین مسیریابی/iptables استفاده می‌کند. سازندهٔ نرم‌افزار مسئول هیچ آسیبی نیست."
    override val rootGranted = "دسترسی روت اعطا شد"
    override val rootDenied = "دسترسی روت رد شد"
    override val experimental = "آزمایشی"
    override val experimentalSubtitle = "کوکی‌های Telemost و موارد دیگر"
    override val privacy = "حریم خصوصی"
    override val privacySubtitle = "برنامه چه چیزی ارسال می‌کند"
    override val providerReportTitle = "گزارش به ارائه‌دهنده اشتراک (ProviderID)"
    override val providerReportSubtitle = "روزی یک بار به ارائه‌دهنده اطلاع بده که اشتراک در حال استفاده است"
    override val providerReportDetails = "اگر ارائه‌دهنده به اشتراک هدر providerid اضافه کند (پنل‌های Remnawave و Happ این کار را می‌کنند)، برنامه روزی یک بار درخواستی به check.happ-proxy.com/provider می‌فرستد. این درخواست شامل شناسه ارائه‌دهنده، شناسه دستگاه (HWID)، شناسه برنامه، سیستم‌عامل و نسخه آن، مدل دستگاه و نسخه برنامه است. اشتراک‌ها بدون این گزارش هم کار می‌کنند. وقتی خاموش باشد این درخواست اصلاً ارسال نمی‌شود. هنگام به‌روزرسانی اشتراک، مشخصات دستگاه همچنان به پنل داده می‌شود، چون پنل برای محدودیت تعداد دستگاه به آن نیاز دارد."
    override val experimentalUnlocked = "تنظیمات آزمایشی باز شد"
    override val legacyUi = "رابط قدیمی"
    override val legacyUiSubtitle = "ظاهر قبلی تنظیمات، صفحه اصلی و صفحه سرور"
    override val hideSshInstall = "پنهان کردن نصب خودکار SSH"
    override val hideSshInstallSubtitle = "حذف دکمه‌های نصب روی VPS از صفحه سرور"
    override val hideSessionButton = "پنهان کردن دکمه «نشست»"
    override val hideSessionButtonSubtitle = "حذف دکمه «نشست» از صفحه اصلی"
    override val sessionTitle = "نشست"
    override val sessionSubtitleExit = "اطلاعات اتصال خروجی"
    override val sessionProvider = "ارائه‌دهنده"
    override val sessionCountry = "کشور"
    override val sessionCity = "شهر"
    override val sessionRegion = "منطقه"
    override val sessionLatitude = "عرض جغرافیایی"
    override val sessionLongitude = "طول جغرافیایی"
    override val sessionNote = "آدرس IP شناسه یکتای اتصال شما به اینترنت است، مانند آدرس فرستنده روی نامه. داده‌ها فقط هنگام باز شدن این پنجره درخواست می‌شوند."
    override val sessionFailed = "دریافت داده ناموفق بود. اتصال را بررسی کنید"
    override val sessionShowIngress = "نمایش بیشتر (اتصال ورودی)"
    override val sessionHideIngress = "پنهان کردن اتصال ورودی"
    override val sessionIngressTitle = "اتصال ورودی"
    override val sessionIngressServer = "سرور"
    override val sessionIngressPort = "پورت"
    override val sessionIngressProtocol = "پروتکل"
    override val sessionIngressTransport = "انتقال"
    override val sessionIngressWarp = "حالت WARP"
    override val sessionIngressNote = "گره‌ای که دستگاه شما ابتدا به آن متصل می‌شود."
    override val speedTestTitle = "تست سرعت"
    override val speedTestSubtitle = "بررسی اتصال شما به اینترنت"
    override val speedTestAgain = "اجرای دوباره"
    override val speedPing = "پینگ"
    override val speedDownload = "دانلود"
    override val speedUpload = "آپلود"
    override val speedMbps = "مگابیت/ث"
    override val speedMs = "میلی‌ثانیه"
    override val speedTestFailed = "تست ناموفق بود. اتصال را بررسی کنید"
    override val notifSpeed = "سرعت در اعلان"
    override val notifSpeedSubtitle = "نمایش بارگیری ↓ و بارگذاری ↑ در کشوی اعلان"

    override val notifPingTitle = "نمایش پینگ در اعلان"

    override val notifPingSubtitle = "روشن: پینگ در خط جداگانه بالای سرعت. خاموش: بعد از نام سرور"

    override val notifPingWord = "پینگ"

    override val notifPingSourceTitle = "منبع پینگ"

    override val notifPingSourceLast = "آخرین (اندازه‌گیری دستی)"

    override val notifPingSourceAuto = "خودکار، از طریق تونل"

    override val notifPingIntervalLabel = "هر چند دقیقه"
    override val speedOnHomeTitle = "سرعت در صفحه اصلی"
    override val speedOnHomeSubtitle = "نمایش ↓ و ↑ زیر پیکربندی انتخاب‌شده"
    override val roomsInNotifTitle = "اتاق‌ها / سرورها در اعلان"
    override val roomsInNotifSubtitle = "نمایش «متصل/کل» اتاق‌ها (olcRTC چنداتاقی) یا سرورها (VK-TURN چندسروره freeturn)"
    override val notifySubExpiryTitle = "اعلان پایان اشتراک"
    override val notifySubExpirySubtitle = "اعلان محلی چند روز پیش از پایان اشتراک."
    override val panelAnnouncementsTitle = "اعلان‌های پنل"
    override val panelAnnouncementsSubtitle = "نمایش اعلان سیستمی هنگامی که مالک پنل اطلاعیه‌ای می‌فرستد."
    override val vpsAutoInstallTitle = "نصب خودکار روی VPS"
    override val vpsAutoInstallSubtitle = "موتور را روی یک VPS مستقر می‌کند."
    override val hideEndpointWhenDescriptionTitle = "پنهان کردن IP و پروتکل هنگام وجود توضیح"
    override val hideEndpointWhenDescriptionSubtitle = "اگر مکان توضیح دارد، به جای پروتکل و IP در نقطه اتصال نمایش داده شود."
    override val twoColumnLayoutTitle = "چیدمان دو ستونی پیکربندی‌ها"
    override val twoColumnLayoutSubtitle = "نمایش فهرست پیکربندی‌ها در صفحه اصلی به صورت شبکه دو ستونی."
    override val showSubscriptionExpiryTitle = "نمایش تاریخ انقضای اشتراک"
    override val showSubscriptionExpirySubtitle = "نمایش «تا dd.mm.yyyy» زیر تاریخ به‌روزرسانی"
    override val showSubscriptionDescriptionTitle = "نمایش توضیحات اشتراک"
    override val showSubscriptionDescriptionSubtitle = "نمایش متن پنل (announce) زیر نام اشتراک"
    override val subscriptionDescriptionLinesTitle = "تعداد خطوط توضیحات اشتراک"
    override val subscriptionDescriptionLinesUnlimited = "نامحدود"
    override val showSubscriptionIconsTitle = "نمایش آیکون اشتراک‌ها"
    override val showSubscriptionIconsSubtitle = "آیکون پنل در سمت چپ نام اشتراک"
    override val subscriptionUserAgentLabel = "User-Agent اشتراک"
    override val subscriptionUserAgentSubtitle = "برنامه در درخواست به پنل اشتراک خود را چه بنامد. به‌طور پیش‌فرض دو درخواست است: اصلی با نام YPtun (نام‌ها و لینک‌های تمیز) و دومی با نام Happ/1.0 (پیکربندی FakeDNS سرور و راه جایگزین وقتی پنل YPtun را رد کند). «Happ» یک درخواست با Happ/1.0 است. «YPtun» یک درخواست با YPtun است و برنامه هرگز خود را Happ معرفی نمی‌کند (FakeDNS از پنل نمی‌آید). «v2rayTun» یک درخواست با v2raytun/<پلتفرم> است."
    override val uaModeBoth = "Happ + YPtun (پیش‌فرض)"
    override val uaModeHapp = "Happ"
    override val uaModeYptun = "YPtun"
    override val uaModeV2raytun = "v2rayTun"
    override val sendDeviceInfoTitle = "ارسال اطلاعات دستگاه به اشتراک‌ها"
    override val sendDeviceInfoSubtitle = "HWID، شناسه برنامه، سیستم‌عامل و مدل دستگاه: پنل‌ها برای محدودیت دستگاه به آن‌ها نیاز دارند"
    override val globalEngineLabel = "موتور VLESS (سراسری)"
    override val globalEngineSubtitle = "هسته برای ترنسپورت‌های مشابه VLESS وقتی تنظیم سرور روی «خودکار» است. تنظیم هر سرور بر این اولویت دارد. xhttp همیشه از Xray استفاده می‌کند."
    override val globalEngineAuto = "خودکار"
    override val telemostCookiesDescription =
        "کوکی‌های یک حساب واردشدهٔ یاندکس (سرایند Cookie، مثلاً " +
            "«Session_id=…; yandexuid=…») — برای کنفرانس‌های خصوصی. در اندروید نمی‌توان هستهٔ " +
            "سفارشی را به‌صورت یک باینری جداگانه اجرا کرد، بنابراین این قابلیت در هستهٔ استاندارد تعبیه شده است."
    override val useTelemostCookies = "استفاده از کوکی‌های Telemost"
    override val useTelemostCookiesSubtitle = "پیوست کوکی‌ها هنگام اتصال به Telemost"
    override val telemostCookieHeader = "سرایند Cookie برای Telemost"
    override val cookiesLoaded = "کوکی‌ها بارگذاری شد"
    override val cookiesReadFailed = "خواندن پرونده ممکن نشد"
    override val loadFromFile = "بارگذاری از پرونده (cookies.txt)"
    override val notifConnected = "متصل شد"
    override fun notifConnectedMode(mode: String) = "$mode متصل شد"
    override val notifWaitingNetwork = "در انتظار شبکه…"
    override val notifReconnecting = "در حال اتصال مجدد…"
    override val notifWaitingTransport = "در انتظار حامل…"
    override val notifConnecting = "در حال اتصال…"
    override val notifAddLocation = "ابتدا یک موقعیت اضافه کنید"
    override val notifAddProxy = "ابتدا یک پراکسی اضافه کنید"
    override val notifAddVkLink = "ابتدا یک پیوند تماس VK اضافه کنید"
    override val notifConnectionFailed = "اتصال ناموفق بود"
    override val notifTunnelFailed = "تونل ناموفق بود"
    override val notifVpnTunnelError = "خطای تونل VPN"
    override val notifSplitTunnelError = "خطای تونل‌سازی تفکیکی"
    override val notifStop = "توقف"
    override val notifVkCaptcha = "VK کپچا می‌خواهد — برای حل ضربه بزنید"

    override val widgetDisconnected = "قطع شده"
    override val widgetNoLocation = "سروری انتخاب نشده"
    override val widgetSettingsTitle = "ظاهر ابزارک"
    override val widgetTheme = "پوسته"
    override val widgetThemeDark = "تیره"
    override val widgetThemeLight = "روشن"
    override val widgetThemeTransparent = "شفاف"
    override val widgetOpacity = "کدری پس‌زمینه"
    override val widgetCorners = "گردی گوشه‌ها"
    override val widgetCornersSmall = "کم"
    override val widgetCornersMedium = "متوسط"
    override val widgetCornersRound = "گرد"
    override val widgetAccent = "رنگ تأکید"
    override val widgetShowSpeed = "نمایش سرعت"
    override val widgetShowControls = "دکمه‌های خودکار و ‹ ›"
    override val widgetDone = "تمام"
    override val vkCaptchaTitle = "کپچای VK"
    override fun proxyManualSetup(httpHostPort: String) =
        "بدون GNOME/KDE پراکسی سیستم تنظیم نمی‌شود — در مرورگر پراکسی HTTP $httpHostPort را وارد کنید"
    override val noFileSelected = "پرونده‌ای انتخاب نشد"
    override val qrImported = "QR وارد شد"
    override val importedFromLink = "از پیوند وارد شد"
    override val qrNotRecognized = "در آن تصویر کد QR پیدا نشد"
    override fun cannotOpenFilePicker(msg: String) = "بازکردن انتخابگر پرونده ممکن نشد: $msg"
    override val configCopied = "پیکربندی رونوشت شد"
    override val copied = "رونوشت شد"
    override val qrTooLarge = "پیکربندی برای کد QR بیش از حد بزرگ است. از «رونوشت» یا «هم‌رسانی» استفاده کنید."
    override val shareScanOrCopy = "کد QR را پویش کنید یا پیوند را رونوشت بگیرید"
    override val closeAction = "بستن"
    override val adminRightsTitle = "دسترسی مدیر"
    override val tunNeedsAdminBody = "حالت تونل یک کارت شبکه می‌سازد و جدول مسیریابی را تغییر می‌دهد و به دسترسی مدیر نیاز دارد. YPtun دوباره اجرا می‌شود و آن را درخواست می‌کند. حالت پراکسی بدون آن کار می‌کند."
    override val restartAsAdmin = "راه‌اندازی مجدد"
    override val otherVpnDetectedTitle = "یک VPN دیگر در حال اجراست"
    override fun otherVpnDetectedBody(names: String) =
        "به نظر می‌رسد کلاینت VPN دیگری در حال اجراست ($names). آن کارت شبکه را در اختیار دارد و می‌تواند مانع برقراری این اتصال شود. بسته شود؟"
    override val closeOtherVpn = "بستن و اتصال"
    override val connectAnyway = "به هر حال متصل شو"
    override val vkCallLink = "پیوند تماس VK"
    override fun vkCallLinkBody(name: String) =
        "پیوند پیوستن VK Calls خود را برای «$name» بچسبانید. می‌توانید چند پیوند " +
            "(هر کدام در یک خط) بچسبانید تا تونل میان تماس‌ها پخش شده و سرعت بیشتر شود."
    override val next = "بعدی"
    override val later = "بعداً"
    override val download = "بارگیری"
    override val updateAvailable = "به‌روزرسانی در دسترس است"
    override val sizeUnknown = "اندازه نامشخص"
    override val noLogEntries = "ورودی‌ای نیست"
    override fun logEntriesCount(n: Int) = "$n ورودی"
    override val locationSettingsTitle = "تنظیمات موقعیت"
    override val lockedLocationNotice = "این اتصال از یک اشتراک رمزگذاری‌شده است: نشانی‌ها، توکن‌ها و کلیدها پنهان‌اند و کپی نمی‌شوند. می‌توانید آن را از فهرست حذف کنید."
    override val settingsSearchHint = "جستجو در تنظیمات"
    override val settingsSearchEmpty = "چیزی پیدا نشد"
    override val proxyLinkOrConfig = "پیوند یا پیکربندی پراکسی"
    override val proxyLink = "پیوند پراکسی"
    override val fieldName = "نام"
    override val locationNamePlaceholder = "نام موقعیت"
    override val engineSection = "موتور"
    override val proxySection = "پراکسی"
    override val proxySectionSubtitle =
        "یک پیوند vless/vmess/trojan/ss، پیکربندی AmneziaWG یا JSON خروجی sing-box را بچسبانید"
    override val mainProxySection = "پراکسی اصلی"
    override val additionalProxySection = "پراکسی دوم"
    override val additionalProxySubtitle =
        "روی پراکسی اصلی: ترافیک ← پراکسی اصلی ← این"
    override val enableAdditionalProxy = "پراکسی اضافی (آبشاری)"
    override val secondProxySameAsMain =
        "این همان سرور پراکسی اصلی است — آبشار به خودش بی‌معناست"
    override val enableWarp = "فعال‌سازی WARP"
    override val warpModeSection = "سمت اتصال WARP"
    override val warpModeClient = "در سمت کلاینت"
    override val warpModeServer = "در سمت سرور"
    override val warpModeClientSubtitle = "ابتدا WARP ← سپس VLESS"
    override val warpModeServerSubtitle = "ابتدا VLESS ← خروج از طریق WARP"
    override val warpProtocolSection = "پروتکل WARP"
    override val warpProtocolWg = "WireGuard"
    override val warpProtocolAwg = "AmneziaWG"
    override val warpProtocolWgSubtitle = "WireGuard ساده (ثبت رسمی Cloudflare). ممکن است DPI آن را مسدود کند"
    override val warpProtocolAwgSubtitle = "AmneziaWG با مبهم‌سازی — در جاهایی که WireGuard مسدود است کار می‌کند"
    override val warpResetConfigButton = "ایجاد مجدد پروفایل WARP"
    override val warpResetConfigSuccess = "پیکربندی WARP بازنشانی شد"
    override val freeturnTransportSection = "حامل Freeturn"
    override val freeturnTransportSubtitle = "نقطهٔ پایانی بازپخش VK TURN و مبهم‌سازی"
    override val wireguardSubtitle = "تونل sing-box از طریق شنودگر محلی freeturn شماره‌گیری می‌کند"
    override val proxyOverVkturn = "پراکسی روی VK-TURN (اختیاری)"
    override val proxyOverVkturnSubtitle =
        "زنجیر کردن یک پراکسی vless/vmess/trojan/ss روی تونل WireGuard"
    override val enableProxy = "فعال‌سازی پراکسی"
    override val vkCallLinksSection = "پیوند(های) تماس VK"
    override val vkCallLinksSubtitle =
        "پیوند شخصی پیوستن VK Calls (الزامی). تا ۵ مورد اضافه کنید — هر تماس اضافی " +
            "پهنای باند را افزایش می‌دهد (تونل میان آن‌ها پخش می‌شود)."
    override fun vkCallLinkNumbered(n: Int) = "پیوند تماس VK شمارهٔ $n (اختیاری)"
    override val additionalCalls = "تماس‌های اضافی"
    override val coreSection = "هسته"
    override val coreSubtitle = "«خودکار» برای xhttp از Xray و در غیر این صورت از sing-box استفاده می‌کند"
    override val coreSubtitleXrayOnly = "xhttp فقط Xray؛ sing-box در دسترس نیست"
    override val connectionType = "نوع اتصال"
    override val vp8Options = "گزینه‌های VP8"
    override val vp8OptionsSubtitle = "تنظیم دقیق کارایی جریان"
    override fun subscriptionsUpdatedCount(n: Int) = "اشتراک‌ها به‌روزرسانی شد: $n"
    override val subscriptionsUpdated = "اشتراک‌ها به‌روزرسانی شد"
    override val subscriptionsUpdateFailed = "به‌روزرسانی اشتراک‌ها ناموفق بود — اتصال اینترنت را بررسی کنید"
    override val subscriptionDeleted = "اشتراک حذف شد"
    override val subscriptionsDeleted = "اشتراک‌ها حذف شد"
    override val configsDeleted = "پیکربندی‌ها حذف شد"
    override val customLocations = "موقعیت‌های سفارشی"
    override val addRelaySetup = "افزودن پیکربندی بازپخش"
    override val importHint = "QR را بپویید، URI را بچسبانید یا پرونده وارد کنید"
    override val importedFromClipboard = "از تخته‌گیره وارد شد"
    override val pingOffline = "آفلاین"
    override val pingOnline = "آنلاین"
    override val pingChecking = "در حال بررسی…"
    override val pingVerify = "برای بررسی دسترس‌پذیری کلیک کنید"
    override val connectivityCheck = "بررسی اتصال"
    override val pingSettings = "پینگ"
    override val pingSettingsSubtitle = "روش، رشته‌ها، مهلت، دقت"
    override val pingMethod = "روش پینگ"
    override val pingTarget = "سایت هدف پینگ"
    override val pingTargetHint = "مثال: https://google.com"
    override val savePingResultsTitle = "ذخیرهٔ نتایج پینگ"
    override val savePingResultsSubtitle =
        "نمایش آخرین نتایج هنگام بازکردن دوبارهٔ برنامه"
    override val showAliveCountTitle = "شمارندهٔ سرورهای در دسترس"
    override val showAliveCountSubtitle =
        "نمایش «فعال/کل» در سربرگ اشتراک بر اساس آخرین پینگ"
    override val showPingControlsTitle = "مکث پینگ و پیشرفت آن"
    override val showPingControlsSubtitle =
        "نمایش دکمه‌های مکث/توقف هنگام پینگ و نوار پیشرفت زیر اشتراک"
    override val appearanceTitle = "ظاهر"
    override val appearanceSubtitle = "نماد برنامه"
    override val appIconHint = "نماد صفحهٔ اصلی چند ثانیه بعد تغییر می‌کند. اگر لانچر نماد قبلی را نگه داشت یا حذف کرد، برنامه را دوباره به صفحهٔ اصلی اضافه کنید."
    override val appIconWithCat = "با گربه"
    override val appIconNoCat = "بدون گربه"
    override val appIconNames = listOf("کلاسیک", "اقیانوس", "غروب", "نعنا", "بنفش", "طلایی", "آسمان", "نئون", "خورشید", "روشن")
    override val pingTimeoutTitle = "مهلت پینگ"
    override val pingTimeoutSubtitle = "حداکثر زمان انتظار برای پاسخ سرور (۲ تا ۱۵ ثانیه)"
    override val pingPrecisionTitle = "دقت پینگ"
    override val pingPrecisionSubtitle = "تعداد دفعات اندازه‌گیری: بهترین زمان نمایش داده می‌شود. سروری که بار اول پاسخ ندهد دوباره بررسی نمی‌شود."
    override val pingPrecisionSingle = "تکی"
    override val pingPrecisionDouble = "دوبل"
    override val pingPrecisionTriple = "سه‌گانه"
    override fun secondsShort(n: Int) = "$n ثانیه"
    override val freeServersLimitTitle = "سقف سرورهای رایگان"
    override val freeServersLimitSubtitle = "حداکثر تعداد سرورهای «سرورهای رایگان»: N سرور اول بر اساس اولویت منبع. تعداد بیشتر، بررسی طولانی‌تر."
    override val freeServersLimitUnlimited = "نامحدود"
    override val freeServersToBackground = "کوچک کردن"
    override val freeServersPagesTitle = "منبع: GitHub Page"
    override val freeServersPagesSubtitle = "سرورهای رایگان از یک فهرست واحد گرفته شوند (تا ۲۰٬۰۰۰ لینک vless از سراسر GitHub، هر ساعت به‌روز می‌شود). خاموش — منابع قبلی"
    override val pingThreadsTitle = "رشته‌های پینگ"
    override val pingThreadsSubtitle = "چند موقعیت هم‌زمان بررسی شوند (۱ تا ۳۰) — برای پینگ و دکمه خودکار"
    override val pingModeAuto = "خودکار"
    override val pingModeTcp = "TCP"
    override val pingModeIcmp = "ICMP"
    override val pingModeProxyGet = "از طریق پروکسی GET"
    override val pingModeProxyHead = "از طریق پروکسی HEAD"
    override val pingResultLabel = "نتیجهٔ پینگ"
    override val pingResultTime = "زمان"
    override val pingResultIcon = "نشان"
    override val pingResultBoth = "نشان و مقدار"
    override val scanQrTitle = "پویش QR"
    override val readyToScan = "آمادهٔ پویش"
    override val subscriptionOrLocationUri = "اشتراک یا URI موقعیت"
    override val cameraPermissionDenied = "دسترسی به دوربین رد شد"
    override val cameraUnavailable = "دوربین در دسترس نیست"
    override val upToDate = "YPtun به‌روز است"
    override fun latestAlreadyDownloaded(channel: String) = "آخرین نسخهٔ $channel قبلاً بارگیری شده است"
    override fun channelUpdateAvailable(channel: String, version: String) = "به‌روزرسانی $channel در دسترس است: $version"
    override fun checkingChannel(channel: String) = "در حال بررسی $channel…"
    override val updateServiceUnavailable = "سرویس به‌روزرسانی در دسترس نیست"
    override val updateCheckFailed = "بررسی به‌روزرسانی ناموفق بود"
    override val allowInstallUpdates = "به YPtun اجازهٔ نصب به‌روزرسانی‌ها را بدهید، سپس دوباره «بارگیری» را بزنید"
    override val locationQr = "QR موقعیت"
    override val subscriptionQr = "QR اشتراک"
    override val subscriptionUpdated = "اشتراک به‌روزرسانی شد"
    override val subscriptionNotUpdated = "اشتراک به‌روزرسانی نشد"
    override fun subscriptionExpiry(dateTime: String, daysLeft: Long) =
        if (daysLeft < 0) "منقضی‌شده $dateTime" else "تا $dateTime"
    override fun subscriptionEvery(hours: Int) = "به‌روزرسانی هر $hours ساعت"
    override fun subscriptionUpdatedAt(dateTime: String) = "به‌روزرسانی‌شده $dateTime"
    override fun subscriptionUntil(date: String) = "تا $date"
    override val subscriptionExpiringSoon = "اشتراک به‌زودی منقضی می‌شود"
    override fun subscriptionExpiryFull(dateTime: String, daysLeft: Long) = when {
        daysLeft < 0 -> "منقضی‌شده $dateTime"
        daysLeft == 0L -> "تا $dateTime · امروز"
        else -> "تا $dateTime · $daysLeft روز دیگر"
    }
    override val updateBannerTitle = "به‌روزرسانی موجود است"
    override val updateBannerAction = "به‌روزرسانی"
    override val updateManual = "دانلود از گیت‌هاب"
    override val addLocationFirst = "ابتدا یک موقعیت اضافه کنید"
    override val completeActiveLocationFirst = "ابتدا موقعیت فعال را کامل کنید"
    override val addValidLocationFirst = "ابتدا یک موقعیت معتبر اضافه کنید"
    override val encryptionKey = "کلید رمزنگاری"
    override val serverHost = "میزبان سرور"
    override val transportToRelay = "حامل (تا بازپخش TURN)"
    override val modeTunnelPayload = "حالت (بار تونل)"
    override val obfuscationProfile = "نمایهٔ مبهم‌سازی"
    override val obfuscationKey = "کلید مبهم‌سازی"
    override val streamsParallel = "جریان‌ها (بازپخش‌های موازی)"
    override val privateKey = "کلید خصوصی"
    override val peerPublicKey = "کلید عمومی همتا"
    override val addressField = "نشانی"
    override val listenPort = "درگاه شنود"
    override val allowedIps = "IPهای مجاز"
    override val muxMultiplex = "Mux (چندتکثیری)"
    override val muxProtocol = "پروتکل Mux"
    override val maxStreamsField = "حداکثر جریان‌ها"
    override val sniffDestination = "شناسایی مقصد (sniff)"
    override val tlsFragmentXray = "تکه‌تکه‌سازی TLS (ضد DPI، Xray)"
    override val coreAuto = "خودکار"
    override fun advancedCoreSettings(core: String) = "تنظیمات پیشرفتهٔ $core"
    override val settingsSectionConnection = "اتصال"
    override val notificationsSettingsTitle = "اعلان‌ها"
    override val notificationsSettingsSubtitle = "سرعت و پینگ در اعلان، پایان اشتراک"
    override val advancedSettingsTitle = "پیشرفته"
    override val advancedSettingsSubtitle = "موتور VLESS، طرح‌های URL، ویرایش پیکربندی"
    override val aboutTitle = "درباره برنامه"
    override val aboutSubtitle = "به‌روزرسانی‌ها، گزارش، راهنما"
    override val coreVersionsLabel = "نسخهٔ هسته‌ها"
    override val themeSection = "پوسته"
    override val startupSection = "رفتار"
    override val alwaysRunAsAdminTitle = "همیشه با دسترسی مدیر اجرا شود"
    override val alwaysRunAsAdminSubtitle = "درخواست UAC در هر شروع ویندوز — برای TUN، Zapret Root و تست ALT"
    override val alwaysRunAsAdminActiveSubtitle = "در حال حاضر با دسترسی مدیر اجرا می‌شود — در هر شروع درخواست خواهد شد"
    override val alwaysRunAsAdminDeclined = "درخواست دسترسی مدیر لغو شد"
    override val homeButtonsSection = "دکمه‌ها"
    override val homeListSection = "فهرست پیکربندی‌ها"
    override val homeSubscriptionsSection = "اشتراک‌ها"
    override val listViewTitle = "نمای فهرست"
    override val listViewSubtitle = "ظاهر صفحه اصلی و فهرست سرورها"
    override val deletionSection = "حذف"
    override val pingSettingsTitle = "تنظیمات پینگ"
    override val pingSpeedSection = "سرعت بررسی"
    override val menuCleanupSection = "پاک‌سازی"
    override val settingsSectionApp = "برنامه"
    override val settingsSectionMore = "بیشتر"
    override val notificationVpnSection = "اعلان VPN"
    override val advancedConfigsSection = "پیکربندی‌ها و پیوندها"
    override val helpSection = "راهنما"
    override val deviceSection = "دستگاه"
    override val addTitle = "افزودن"
    override val addLinkLabel = "پیوند، کلید یا پیکربندی"
    override val addPaste = "چسباندن"
    override val addLinkHint = "JSON ‏Xray/sing-box، AmneziaWG، ‏OpenVPN .ovpn یا پیوندها — هر کدام در یک خط"
    override val addButton = "افزودن"
    override val addFromQr = "کد QR"
    override val addFromFile = "از فایل"
    override val addNoSubscriptionSection = "اشتراک ندارید؟"
    override val addFreeServersSubtitle = "سرورهای سالم را در فهرست‌های عمومی پیدا می‌کنیم"
    override val addManualTitle = "ساخت دستی"
    override val addManualSubtitle = "olcRTC، VK-TURN، Turnable، WireGuard و بیشتر"
    override val addDetectedJson = "پیکربندی JSON"
    override val freeServersHowMany = "چند سرور بررسی شود"
    override val freeServersSourceSection = "منبع"
    override val freeServersFind = "یافتن سرورها"
    override val manualIntro = "انتخاب کنید ترافیک از چه راهی برود. فیلدهای آن در مرحله بعد می‌آیند."
    override val manualViaServices = "از راه تماس‌ها و سرویس‌ها"
    override val manualOwnServer = "سرور خودتان"
    override val manualLinkNote = "VLESS، VMess، Trojan، Shadowsocks و Hysteria2 با پیوند افزوده می‌شوند — آن را در صفحه قبل بچسبانید."
    override val engineStealthName = "olcRTC"
    override val engineStealthDesc = "تونل از راه اتاق تماس تصویری: Telemost، Jazz، MTS Link، DION، Kontur Talk، VK Calls، Jitsi"
    override val engineChainName = "olcRTC + پراکسی"
    override val engineChainDesc = "پراکسی شما درون تونل olcRTC"
    override val engineVkTurnDesc = "WireGuard از راه سرورهای TURN تماس‌های VK"
    override val engineOpenFluxDesc = "از راه Yandex Docs یا تماس MAX تا گره خودتان"
    override val engineWireguardDesc = "فایل .conf یا کلیدها به‌صورت دستی"
    override val engineSnolcDesc = "تونل رمزنگاری‌شده TCP تا گره خودتان"
    override val engineMasterDnsDesc = "تونل از راه درخواست‌های DNS — وقتی فقط DNS باز است"
    override val engineStandardName = "پراکسی مستقیم"
    override val engineStandardDesc = "VLESS، VMess، Trojan، Shadowsocks — از پیوند یا اشتراک"
    override val engineGroupProxy = "پراکسی"
    override val engineTypeTitle = "نوع اتصال"
    override val howToConnectSection = "نحوه اتصال"
    override val extraProtectionSection = "حفاظت بیشتر"
    override val warpSubtitle = "خروج به اینترنت از راه Cloudflare WARP"
    override val autoInstallTitle = "نصب سرور روی VPS"
    override val autoInstallText = "با SSH به VPS شما وصل می‌شویم، سرور را نصب می‌کنیم و فیلدهای زیر را خودمان پر می‌کنیم. فقط IP و گذرواژه لازم است."
    override val autoInstallButton = "نصب روی VPS"
    override val autoInstallOrManual = "یا فیلدهای زیر را دستی پر کنید"
    override val deleteLocationButton = "حذف سرور"
    override val subscriptionActionRefresh = "به‌روزرسانی"
    override val subscriptionActionShare = "اشتراک‌گذاری"
    override val subscriptionActionPanel = "پنل"
    override val subscriptionForAllServers = "برای همه سرورهای اشتراک"
    override fun addDetectedMany(n: Int) = "پیوندها: $n"
    override fun addDetectedSubscription(host: String) = if (host.isBlank()) "اشتراک" else "اشتراک · $host"
    override fun addDetectedKey(proto: String) = "کلید $proto"
    override fun addDetectedConfig(kind: String) = "پیکربندی $kind"
    override fun subscriptionExpiresIn(date: String, days: Long) = if (days < 0) "پایان یافت $date" else "تا $date · $days روز مانده"
    override fun subscriptionServersCount(total: Int, alive: Int?) = "سرورها: $total" + (alive?.let { " · پاسخ‌گو $it" } ?: "")
}

object ZhStrings : Strings {
    override val languageName = "中文"
    override val navConnection = "连接"
    override val navSettings = "设置"
    override val connectionTime = "连接时长"
    override val refreshSubscriptions = "刷新订阅"
    override val configurations = "配置"
    override val labelSetup = "设置"
    override val labelStop = "停止"
    override val labelStart = "启动"
    override val addCustomLocation = "添加自定义节点"
    override val addSubscription = "添加订阅"
    override val groupPinToTop = "置顶"
    override val groupUnpinFromTop = "取消置顶"
    override val groupSortByPing = "按延迟排序"
    override val groupAutoUpdate = "自动更新"
    override val refreshThisSubscription = "更新订阅"
    override val renameSubscription = "重命名"
    override val renameSubscriptionHint = "留空则恢复原名称"
    override val subscriptionLink = "订阅链接"
    override val subscriptionLinkHint = "新链接（http/https）。服务器、名称和设置会保留，订阅会立即从新链接刷新。"
    override val subscriptionLinkReadOnlyHint = "无法修改此订阅的链接"
    override val subscriptionLinkRejected = "链接被拒绝：必须是 http/https 地址，且不能与其他订阅相同"
    override val subscriptionCascadeTitle = "整个订阅的级联"
    override val subscriptionCascadeHint = "代理链接（vless://、vmess://、trojan://、ss://）。将作为第二代理写入订阅的所有服务器，刷新后保留。留空 — 移除"
    override val subscriptionCascadeApply = "应用到全部"
    override val subscriptionCascadeRemove = "移除级联"
    override val subscriptionCascadeRejected = "级联被拒绝：需要可用的代理链接"
    override val subscriptionCopyJson = "复制订阅 JSON"
    override val subscriptionJsonCopied = "JSON 已复制 ✓"
    override val subscriptionJsonEmpty = "无可复制内容：订阅服务器无法表示为 JSON"
    override val exitApp = "退出"
    override val simpleModeShort = "极简"
    override val simpleModeTunnel = "隧道"
    override val simpleModeProxy = "代理"
    override val simpleModeRuNoAds = "俄罗斯无广告"
    override val simpleModeRuWithAds = "俄罗斯有广告"
    override val simpleModeServersTitle = "服务器"
    override val freeServersAvailableFmt = "可用服务器数量：%d"
    override val reorderDone = "完成"
    override val reorderButton = "排序"
    override val zapretTitle = "Zapret（DPI 绕过）"
    override val zapretSubtitleExists = "位置已创建（最多允许 1 个）"
    override val zapretSubtitleFree = "无需服务器的免费本地 DPI 绕过（1 个位置）"
    override val zapretSubtitleFreeShort = "无需服务器的免费本地 DPI 绕过"
    override val zapretCreatedSnackbar = "已创建 Zapret (DPI) 位置"
    override val ownVlessDesc = "自建 VLESS 服务器：粘贴链接或手动填写"
    override val ownHysteria2Desc = "自建 Hysteria 2 服务器 (QUIC)：粘贴链接或手动填写"
    override val ownSstpDesc = "自建 SSTP 服务器：粘贴链接或手动填写"
    override val ownNaiveDesc = "自建 Naïve 服务器 (HTTPS/QUIC)：粘贴链接或手动填写"
    override val panelSectionTitle = "YPtun 面板"
    override val panelInstallTitle = "安装 YPtun 面板"
    override val panelInstallSubtitle = "在自己的 VPS 上部署用于管理服务器和节点的 Web 面板"
    override val lockedVkAutoCallHint = "登录 VK 后将自动创建通话（此栏可留空）。"
    override val lockedVkTeamsOptionalHint = "VK Teams 可选（留空或填写备用链接）。"
    override val lockedVkAutoCreateLabel = "自动创建 VK 通话（已登录时）"
    override val lockedVkAuthModeTitle = "VK 认证模式 (qWDTT)"
    override val lockedAuthAuto = "自动"
    override val lockedAuthAccount = "VK 账号"
    override val lockedAuthAnonymous = "匿名"
    override val lockedRawModeLabel = "Raw 模式（无 WireGuard 的 SOCKS5）"
    override val lockedVideoObfsLabel = "视频混淆（默认音频）"
    override val lockedTurnTcpLabel = "通过 TCP 使用 TURN（而非 UDP）"
    override val lockedAutoCaptchaLabel = "自动识别 VK 验证码"
    override val lockedTurnStreamsLabel = "TURN 流数（0 = 自动）"
    override val serverRestart = "重启"
    override val serverUninstallVps = "从 VPS 卸载"
    override val serverClose = "关闭"
    override val serverCancel = "取消"
    override val newYearThemeTitle = "新年主题"
    override val newYearThemeOn = "已开启（12月26日–1月14日）"
    override val newYearThemeOff = "已关闭"
    override val ofInstallTitle = "自动安装 OpenFlux 出口节点"
    override val ofInstallDescFmt = "通过 SSH 连接 VPS，下载 OpenFlux 并作为 systemd 服务启动出口节点（%s）。"
    override val ofVpsHostLabel = "VPS IP/主机"
    override val ofSshLoginLabel = "SSH 用户名"
    override val ofSshPortLabel = "端口"
    override val ofDirectPortSuffix = "VPS 端口"
    override val ofCupsRoomsSuffix = "房间（留空 = 自动创建）"
    override val ofLinksSuffix = "链接（每行一个）"
    override val ofSecretAutoHint = "加密密钥 (AES-256-GCM) 将自动生成并填入该位置。"
    override val ofMaxTokenLabel = "出口节点 MAX 令牌"
    override val ofMaxTokenHint = "供客户端呼叫的独立账号，仅保存在 VPS 上。"
    override val ofMailruLinksLabel = "Mail.ru 链接（一个或多个）"
    override val ofCupsRoomsLabel = "cups.online 房间（留空 = 在 VPS 创建）"
    override val ofTelemostLinksLabel = "Telemost 链接（一个或多个）"
    override val ofYandexDocLinksLabel = "Yandex 文档链接（一个或多个）"
    override val ofCupsPlaceholder = "留空以自动创建\n或粘贴已有列表 / 链接"
    override val ofCupsSupportHint = "留空时节点会在 interview.cups.online 自动创建所选数量的房间并写入该位置。"
    override val ofMultiLinksSupportHint = "可每行填写多个链接，节点与客户端会自动合并为多房间以提升速度。"
    override val ofCupsCountTitle = "cups.online 房间数量（多房间）"
    override val ofCupsCustomCountFmt = "自定义房间数（%s）"
    override val ofNodeModeTitle = "节点工作模式"
    override val ofNodeModeL3 = "L3（高速，3 倍速度）"
    override val ofNodeModeL4 = "L4（兼容）"
    override val ofNodeModeL3Hint = "L3 包模式（CAP_NET_RAW + 仅针对节点 IP 的 RST 规则）远快于 L4，推荐用于多传输。"
    override val ofNodeModeL4Hint = "L4 流模式（gVisor）无需 iptables/原始套接字，但吞吐量较低。"
    override val ofInstallError = "安装失败"
    override val ofDone = "完成"
    override val ofRunning = "正在安装…"
    override val ofInstallOrUpdate = "安装 / 更新"
    override val edManualSetupFmt = "%s — 手动配置"
    override val edServerAddress = "服务器地址"
    override val edPort = "端口"
    override val edUsername = "用户名"
    override val edPassword = "密码"
    override val edPasswordAuth = "密码 (auth)"
    override val edSniDefaultHost = "默认与服务器地址相同"
    override val edAlpnComma = "ALPN（逗号分隔）"
    override val edPortHopping = "端口跳跃 (mport / ports)"
    override val edPortHoppingPlaceholder = "例如：443,5000-6000"
    override val edObfsType = "混淆类型 (obfs)"
    override val edObfsPlaceholder = "salamander、gecko 或留空"
    override val edObfsPassword = "混淆密码"
    override val edMinPacketSize = "最小包大小 (minPacketSize)"
    override val edMaxPacketSize = "最大包大小 (maxPacketSize)"
    override val edUpMbps = "上传速率 (Mbps)"
    override val edDownMbps = "下载速率 (Mbps)"
    override val edAutoZero = "0 = 自动"
    override val edAllowInsecureTitle = "允许不安全 TLS"
    override val edAllowInsecureSubtitle = "allowInsecure — 跳过服务器证书验证"
    override val edTransport = "传输协议"
    override val edSecurity = "安全"
    override val edNaiveQuicSubtitle = "使用 naive+quic:// 代替 naive+https://"
    override val olcInstallTitle = "在 VPS 上安装 olcRTC"
    override val olcInstallDescFmt = "通过 SSH 连接 VPS，为每个房间启动一个 olcRTC 进程（%s）。加密密钥将在服务器上生成并写入位置。"
    override val olcServiceLabel = "服务"
    override val olcTransportLabel = "传输"
    override val olcJitsiInstance = "Jitsi 实例"
    override val olcRoomsLabelFmt = "房间（每行一个，最多 %s 个）"
    override val olcServerDns = "服务器 DNS"
    override val olcAppliedNote = "\n房间和密钥已写入位置。"
    override val pnTitleFmt = "YPtun 面板 (v%s)"
    override val pnDescFmt = "在 Debian/Ubuntu VPS 上部署 YPtun 面板 Docker 容器，可在面板中一键下载对应客户端版本 %s 的核心。"
    override val pnInstalledFmt = "面板已安装（分支/标签：%s）。"
    override val pnAdminUrlFmt = "管理地址：%s"
    override val pnSshTunnelFmt = "SSH 隧道（无域名时）：\n%s"
    override val pnCopySsh = "复制 SSH"
    override val pnOpenPanel = "打开面板"
    override val pnVpsHostLabel = "VPS IP 或域名"
    override val pnPanelPort = "面板端口"
    override val pnPanelDomainOpt = "域名 / URL（可选）"
    override val pnAccessTitle = "面板访问方式："
    override val pnAccessPublic = "通过 IP / 域名 (0.0.0.0)"
    override val pnAdminUser = "管理员账号"
    override val pnAdminPass = "管理员密码"
    override val pnInstallBtn = "安装面板"
    override val pnInstallingBtn = "正在安装…"
    override val pnInstallError = "面板安装失败"
    override val mdnsLbAuto = "自适应"
    override val mdnsLbLowestLatency = "最低延迟"
    override val mdnsLbRoundRobin = "轮询"
    override val mdnsLbWeighted = "加权"
    override val mdnsResolversTitle = "DNS 解析器"
    override val mdnsModeAuto = "自动 (Smart Pool)"
    override val mdnsModeCustom = "自定义 / DoT / DoH"
    override val mdnsResolversFieldLabel = "DNS 解析器 (UDP / TCP / DoT / DoH)"
    override val mdnsResolversFieldHint = "用逗号或换行分隔，支持 IP、CIDR (192.168.1.0/30)、tcp://、dot://、https:// 和 auto。"
    override val mdnsSmartPoolTitle = "在列表上启用 Smart Pool"
    override val mdnsSmartPoolReqHint = "已自动开启：DoT / DoH / TCP 及 \"auto\" 模式需要此项。"
    override val mdnsSmartPoolOptHint = "检测隧道连通性并防止限速（使用 VPS 直连 IP 时请关闭）。"
    override val mdnsAutoActiveTitle = "自动解析器发现已启用 (auto)"
    override val mdnsAutoActiveDescFmt = "Smart Pool 从内置目录（~5000+ 服务器）中最多挑选 %s 个可用 DNS，逐一验证隧道连通性并记住最快的服务器。"
    override val mdnsAutoActiveNote = "注意：\"auto\" 模式需要隧道域名配置指向你 VPS 的 NS 记录。若为直连 IP 模式，请切换至“自定义 / DoT / DoH”并关闭 Smart Pool。"
    override val mdnsLbTitle = "Smart Pool 负载均衡"
    override val mdnsPoolSizeTitle = "池中最大活跃解析器数"
    override val mdnsCountryLabel = "优先国家/地区（ISO，可选）"
    override val mdnsCountryPlaceholder = "RU, DE, NL — 留空表示不限"
    override val vkAccountTitle = "VK 账号"
    override val vkAccountSubtitle = "用于 freeturn、qWDTT 和 Turnable 的 VK 登录"
    override val addPasteSubtitle = "链接、Xray/sing-box JSON、AmneziaWG 和 OpenVPN .ovpn"
    override val visitSubscriptionPage = "打开订阅页面"
    override val sshAuthUseKey = "使用 SSH 密钥登录"
    override val sshPasswordLabel = "SSH 密码"
    override val sshKeyLabel = "SSH 私钥"
    override val sshKeyPassphraseLabel = "密钥口令（如有）"
    override val sshKeyLoadFromFile = "从文件加载"
    override val telegramProxyTitle = "Telegram 代理"
    override val telegramProxySubtitle = "为 Telegram 提供后台 SOCKS5。首次启用需联网，随后在 Telegram 的代理设置中填入该地址（或点击“打开 Telegram”）。"
    override val telegramProxyNotifActive = "Telegram 代理已启用"
    override val telegramProxyRegionNote = "⚠️ 仅在部分地区可用（主要是俄罗斯），并非所有运营商都支持。"
    override val telegramProxyGenerating = "正在生成配置……（需要联网）"
    override val telegramProxyRunning = "已启用"
    override val telegramProxyError = "错误"
    override val telegramProxyLogin = "用户名"
    override val telegramProxyPassword = "密码"
    override val telegramProxyCopyLink = "复制"
    override val telegramProxyLinkCopied = "链接已复制"
    override val telegramProxyOpen = "打开"
    override val groupDelete = "删除订阅"
    override val delete = "删除"
    override val cancel = "取消"
    override fun selectedCount(count: Int) = "已选择：$count"
    override val deleteSubscriptionTitle = "删除订阅？"
    override fun deleteSubscriptionMessage(count: Int) =
        "该订阅的全部配置（$count）都将被删除。"
    override val deleteAllSubscriptionsTitle = "删除所有订阅？"
    override val deleteAllSubscriptionsMessage =
        "所有订阅配置都将被删除，自定义节点会保留。"
    override val deleteAllConfigsTitle = "删除所有配置？"
    override val deleteLocationTitle = "删除配置？"
    override val deleteLocationMessage = "该节点将被删除，此操作无法撤销。"
    override val deleteAllConfigsMessage =
        "所有配置和订阅都将被删除，此操作无法撤销。"
    override val menuDeleteAllSubscriptions = "删除所有订阅"
    override val menuDeleteAllConfigs = "删除所有配置"
    override val menuAutoConnect = "自动（最快）"
    override val autoButtonLabel = "自动"
    override val autoConnectSearching = "正在查找最快的服务器…"
    override val autoConnectNoServers = "没有可用的服务器"
    override val autoConnectFailed = "无法连接到任何服务器"
    override fun autoConnectConnected(name: String) = "已连接：$name"
    override val menuDeleteUnreachable = "删除不可达节点"
    override val menuDeleteDuplicates = "删除重复项"
    override val createFolder = "创建分组"
    override val folderEmpty = "分组为空 — 长按节点添加到此分组"
    override val folderRename = "重命名"
    override val folderDelete = "删除分组"
    override val folderDeleteTitle = "删除分组？"
    override val folderDeleteMessage = "分组将被删除。其中的节点和订阅不会被删除，会回到主列表。"
    override val newFolderTitle = "新建分组"
    override val folderNameHint = "分组名称"
    override val moveToFolder = "移动到分组"
    override val removeFromFolder = "移出分组"
    override val chooseFolderTitle = "选择分组"
    override val newFolderOption = "新建分组……"
    override val folderCreate = "创建"
    override val folderSave = "保存"
    override val deleteUnreachableTitle = "删除不可达节点？"
    override val deleteUnreachableMessage =
        "上次延迟测试中不可达的自定义节点将被删除，订阅不受影响。"
    override val deleteDuplicatesTitle = "删除重复项？"
    override val deleteDuplicatesMessage =
        "配置完全相同的重复自定义节点将被删除（保留一份），订阅不受影响。"
    override fun unreachableDeleted(count: Int) = "已删除不可达节点：$count"
    override fun duplicatesDeleted(count: Int) = "已删除重复项：$count"
    override val noUnreachableFound = "未发现不可达节点"
    override val noDuplicatesFound = "未发现重复项"
    override val settings = "设置"
    override val dynamicTheme = "动态主题"
    override val dynamicThemeOn = "使用 Android 系统配色"
    override val dynamicThemeOff = "使用 YPtun 配色"
    override val lightTheme = "浅色主题"
    override val lightThemeOn = "白色背景，忽略系统深色主题"
    override val lightThemeOff = "深色背景"
    override val coloredPingTitle = "彩色延迟"
    override val coloredPingOn = "绿色 (<150ms)、黄色 (<300ms)、橙色 (≥300ms)"
    override val coloredPingOff = "始终绿色"
    override val animatedGlowTitle = "连接按钮波纹动画"
    override val animatedGlowOn = "连接成功时扩散波纹动效"
    override val animatedGlowOff = "静态发光"
    override val routing = "分流"
    override val routingSubtitle = "绕过局域网/俄罗斯、拦截广告、自定义域名"
    override val trafficSettings = "流量设置"
    override val trafficSettingsSubtitle = "DNS、多路复用、域名策略"
    override val connectionSettings = "连接设置"
    override val connectionSettingsSubtitle = "模式、SOCKS5 代理、分应用分流"
    override val subscriptionsSharing = "订阅与分享"
    override val updates = "更新"
    override val applicationSettings = "应用设置"
    override val applicationSettingsSubtitle = "自动连接、删除确认"
    override val urlSchemes = "URL 方案"
    override val urlSchemesSubtitle = "深度链接导入与控制"
    override val logs = "日志"
    override val logsSubtitle = "诊断与导出"
    override val info = "信息"
    override fun version(v: String) = "版本：$v"
    override fun xrayVersion(v: String) = "Xray：$v"
    override fun singboxVersion(v: String) = "sing-box：$v"
    override fun vkturnVersion(v: String) = "VK-TURN (freeturn)：$v"
    override fun wdttVersion(v: String) = "VK-TURN (WDTT)：$v"
    override fun awgVersion(v: String) = "AmneziaWG：$v"
    override fun olcrtcVersion(v: String) = "OLCRTC：$v"
    override fun domainStrategyName(v: String) = when (v) {
        "prefer_ipv4" -> "优先 IPv4"
        "prefer_ipv6" -> "优先 IPv6"
        "ipv4_only" -> "仅 IPv4"
        "ipv6_only" -> "仅 IPv6"
        else -> v
    }
    override fun hwid(v: String) = "HWID：$v"
    override val community = "社区"
    override val termsOfUse = "使用条款"
    override val howToConnect = "如何连接？"
    override val featuresGuideTitle = "应用功能与设置说明"
    override val featuresGuideSubtitle = "在 GitHub 查看所有设置的详细说明"
    override val donate = "支持项目"
    override val donateSubtitle = "USDT · TON · GRAM — 点按复制地址"
    override val donateAddressCopied = "钱包地址已复制"
    override val supportProjectThanks = "项目依靠您的支持 — 谢谢！"
    override val supportCrypto = "加密货币"
    override val supportDonationAlertsHint = "俄罗斯银行卡、SBP · 适用于俄罗斯"
    override val supportVpnSub = "开发者的 VPN 订阅"
    override val supportVpnSubHint = "向作者购买 VPN 以支持项目 · Telegram @quofortpostbot"
    override val supportGithubStar = "在 GitHub 上点个星标"
    override val supportGithubStarHint = "免费支持项目的方式"
    override val autoConnectTitle = "启动时自动连接"
    override val autoConnectSubtitle = "打开应用时连接到选定的配置"
    override val showAutoButtonTitle = "主屏“自动”按钮"
    override val showAutoButtonSubtitle = "连接按钮旁的圆形按钮 — ping 所有服务器并连接到最快的"
    override val showGroupAutoPickTitle = "订阅和分组的最快服务器按钮"
    override val showGroupAutoPickSubtitle = "订阅、文件夹或自定义列表上的按钮 — ping 其中的服务器并连接到最快的"
    override val energySaverTitle = "省电模式"
    override val energySaverSubtitle = "降低电量消耗：减少健康检查频率、不记录日志。可能减慢自动恢复；下次连接时生效"
    override val batteryOptTitle = "关闭电池优化"
    override val batteryOptSubtitle = "让 VPN 在长时间空闲的后台不掉线。打开系统设置"
    override val batteryOptDone = "电池优化已关闭 ✓"
    override val confirmDeleteTitle = "删除确认"
    override val confirmDeleteSubtitle = "删除订阅和配置前先询问"
    override val allowConfigEditingTitle = "允许编辑配置"
    override val allowConfigEditingSubtitle = "位置编辑器会显示配置的全部参数用于精细调整（AmneziaWG：Jc、Jmin、Jmax、S1–S4、H1–H4、I1–I5 等）。错误的值会使隧道失效"
    override val shareUniversalLinkTitle = "分享时使用通用链接"
    override val shareUniversalLinkSubtitle = "开启：包含整个位置（引擎、代理、设置）的 yptun:// 链接。关闭：具体协议的链接（vless://、freeturn:// 等）；OpenFlux、Snolc 和 MasterDNS 没有自己的链接，仍分享 yptun://"
    override val awgTuningTitle = "AmneziaWG：精细调整"
    override val awgTuningHint = "数值必须与服务器一致。留空表示不设置该参数。更改在保存位置时生效"
    override val wgProtocolTitle = "协议"
    override val wgLoadFile = "加载 AWG/WG 配置文件"
    override val wgLoaded = "配置已加载"
    override val wgReplaceFile = "替换配置文件"
    override val wgMissingPrefix = "缺少："
    override val wgConnectionTitle = "连接（密钥、地址、对端）"
    override val language = "语言"
    override val dns = "DNS"
    override val remoteDnsLabel = "远程 DNS（经代理）"
    override val remoteDns2Label = "第二远程 DNS（可选）"
    override val directDnsLabel = "直连 DNS（引导）"
    override val dnsFormatsHint = "可填普通 IP 或 DoH/DoT/DoQ：https://dns.google/dns-query、tls://1.1.1.1、quic://dns.adguard-dns.com"
    override val domainStrategy = "域名策略"
    override val multiplexing = "多路复用"
    override val useMux = "启用 Mux"
    override val useMuxSubtitle = "更快，但可能降低连接稳定性"
    override val muxMaxConnections = "最大连接数（1–64）"
    override val fragmentation = "分片（Xray）"
    override val useFragment = "启用分片"
    override val useFragmentSubtitle = "拆分 TLS 数据包以规避 DPI。需要 Xray 内核。"
    override val fragmentPackets = "数据包（tlshello 或 1-3）"
    override val fragmentLength = "长度（例如 50-100）"
    override val fragmentInterval = "间隔，毫秒（例如 10-20）"
    override val mtuLabel = "MTU（1280–9000）"
    override val blockRuDomains = "拦截 RU 域名"
    override val blockRuDomainsSubtitle = "内置俄罗斯域名列表 → 0.0.0.0。需要 Xray 内核。"
    override val fakeDnsTitle = "FakeDNS"
    override val fakeDnsSubtitle = "用合成 IP 应答 DNS — 应用永远看不到真实地址；域名在代理后端解析。带有自身 fakedns 的订阅配置按原样使用。"
    override val saveAndApply = "保存并应用"
    override val routingTitle = "分流与规则"
    override val bypassLan = "绕过局域网"
    override val bypassLanSubtitle = "本地/私有地址直连"
    override val showSystemApps = "系统应用"
    override val bypassRussia = "绕过俄罗斯"
    override val bypassRussiaSubtitle = "RU 站点和 IP 直连（geoip + geosite）"
    override val bypassChina = "绕过中国"
    override val bypassChinaSubtitle = "中国站点和 IP 直连（AliDNS + geoip + geosite）"
    override val blockAds = "拦截广告"
    override val blockAdsSubtitle = "拒绝广告/跟踪域名"
    override val directDomains = "直连域名"
    override val blockedDomains = "拦截域名"
    override val domainsPlaceholder = "example.com，每行一个"
    override val presets = "预设"
    override val presetRuDirect = "俄罗斯直连"
    override val presetCnDirect = "中国直连"
    override val presetIrDirect = "伊朗直连"
    override val presetAdsBlock = "拦截广告"
    override val presetRuAds = "俄罗斯 + 无广告"
    override val presetAllVpn = "全部走 VPN"
    override val presetReset = "重置"
    override val sbRoutingAdvanced = "Sing-box 分流（高级）"
    override val sbRoutingAdvancedDesc =
        "原样的 sing-box JSON。它们先于上方开关执行。 " +
            "规则示例：[{\"domain_suffix\":[\"openai.com\"],\"outbound\":\"direct\"}]"
    override val sbRouteRulesLabel = "route.rules（JSON 数组）"
    override val sbRuleSetLabel = "rule_set（JSON 数组）"
    override val sbInvalidJsonArray = "JSON 数组无效"
    override val routingTabSimple = "简单"
    override val routingTabRules = "规则"
    override val routingTabHapp = "方案"
    override val routingShareAllButton = "导入/导出全部设置"
    override val routingShareAllTitle = "分流设置"
    override val routingShareAllDesc = "将所有方案复制为一条 yptun://routing 链接，或粘贴一条以导入。"
    override val routingExportCopy = "复制链接"
    override val routingImportPaste = "粘贴 yptun://routing"
    override val routingImportApply = "导入"
    override val routingImportInvalid = "链接无效"
    override val routingRulesTitle = "分流规则"
    override val routingRulesDesc = "自定义的 v2rayNG 风格规则列表。运行于 sing-box 内核；规则自上而下生效。"
    override val routingRulesEmpty = "暂无规则，添加第一条吧。"
    override val routingRuleAdd = "添加规则"
    override val routingRuleEdit = "规则"
    override val routingRuleDelete = "删除规则"
    override val routingRuleName = "规则名称"
    override val routingRuleOutbound = "出站"
    override val routingRuleDomains = "域名"
    override val routingRuleIps = "IP / geoip"
    override val routingRuleSource = "来源（IP）"
    override val routingRulePort = "端口"
    override val routingRuleSourcePort = "来源端口"
    override val routingRuleNetwork = "网络"
    override val routingRuleNetworkType = "网络类型"
    override val netTypeWifi = "Wi-Fi"
    override val netTypeCellular = "蜂窝"
    override val netTypeEthernet = "以太网"
    override val netTypeOther = "其他"
    override val routingRuleProtocol = "协议"
    override val routingRuleClient = "客户端（TLS）"
    override val routingRuleMetered = "计费网络"
    override val routingRuleClashMode = "Clash 模式"
    override val routingRuleApps = "应用（包名）"
    override val routingRulePackageRegex = "包名正则"
    override val routingRuleEnabled = "启用"
    override val routingRuleNetworkAny = "任意"
    override val routingOutProxy = "走代理"
    override val routingOutDirect = "直连"
    override val routingOutBlock = "拦截"
    override val routingRuleAction = "分流动作"
    override val routingActionRoute = "路由"
    override val routingActionRouteOptions = "路由选项"
    override val routingActionSniff = "嗅探"
    override val routingActionResolve = "解析"
    override val routingActionHijackDns = "劫持 DNS"
    override val routingActionReject = "拒绝"
    override val routingProfiles = "分流方案"
    override val routingProfilesSubtitle = "Happ 兼容规则 — 全局或按节点"
    override val routingProfileGlobal = "全局方案"
    override val routingProfileNone = "无方案"
    override val routingProfileGlobalHint = "除非某节点设置了自己的方案，否则应用于每个连接"
    override val routingProfileAdd = "创建方案"
    override val routingPresets = "预设"
    override val routingPresetChina = "中国直连"
    override val routingPresetChinaDesc = "中国大陆网站和 IP 直连，其余走代理"
    override val routingPresetIran = "伊朗直连"
    override val routingPresetIranDesc = "伊朗网站和 IP 直连，其余走代理"
    override val routingProfileDnsHint = "此方案的 DNS（留空则使用流量设置）"
    override val routingProfileImportLink = "导入 happ:// 链接"
    override val routingProfilePasteHint = "happ://routing/add/…"
    override val routingProfileNewName = "新方案"
    override val routingProfileName = "名称"
    override val routingProfileDelete = "删除方案"
    override val routingProfileShare = "分享 happ:// 链接"
    override val routingProfileGlobalProxy = "全部流量走代理"
    override val routingProfileGlobalProxyDesc = "其余直连，“走代理”列表除外"
    override val routingProfileRouteOrder = "规则顺序"
    override val routingProfileDomainStrategy = "域名策略"
    override val routingExpert = "专家设置"
    override val routingExpertDesc = "分别为 Xray 和 sing-box 微调分流"
    override val routingExpertInherit = "默认"
    override val routingExpertSniffing = "域名嗅探"
    override val routingExpertSniffingDesc = "domain:/geosite: 规则需要它才能按 SNI/Host 匹配。否则 .ru 规则不起作用。"
    override val routingExpertRouteOnly = "仅路由（routeOnly）"
    override val routingExpertRouteOnlyDesc = "仅为路由检测域名，但仍连接原始地址。"
    override val routingExpertResolve = "解析域名（resolve）"
    override val routingExpertResolveDesc = "将域名解析为 IP，以便 geoip:/ip 规则匹配。"
    override val routingProxySites = "走代理：站点"
    override val routingProxyIp = "走代理：IP"
    override val routingDirectSites = "直连：站点"
    override val routingDirectIp = "直连：IP"
    override val routingBlockSites = "拦截：站点"
    override val routingBlockIp = "拦截：IP"
    override val routingSelectorsHint = "geosite:ru、domain:vk.com — 每行一个"
    override val routingIpSelectorsHint = "geoip:ru、asn:62041、10.0.0.0/8 — 每行一个"
    override val routingGeoDatabases = "Geo 数据库（geoip.dat / geosite.dat）"
    override val routingGeoDatabasesDesc = "Xray 内核上使用 geoip:/geosite: 选择器时需要。从下方来源下载。"
    override val routingGeoUpdate = "更新 Geo 数据库"
    override val routingGeoUpdating = "正在下载……"
    override val routingGeoNever = "未下载"
    override val routingGeoipUrl = "geoip.dat URL"
    override val routingGeositeUrl = "geosite.dat URL"
    override val routingProfileSaved = "方案已保存"
    override val routingProfileImported = "分流方案已导入"
    override val routingProfileInvalidLink = "分流链接无效"
    override val routingProfileEmpty = "暂无方案"
    override fun routingGeoUpdated(ts: String) = "已更新：$ts"
    override fun routingProfileRuleCount(n: Int) = "$n 条规则"
    override val locationRoutingProfile = "分流"
    override val locationRoutingGlobalDefault = "全局"
    override val urlSchemeAddConfig = "添加配置"
    override val urlSchemeAddSubscription = "添加订阅"
    override val urlSchemeControl = "控制"
    override val copy = "复制"
    override val addConnection = "添加连接"
    override val addConnectionSubtitle = "订阅或自定义节点"
    override val scanQr = "扫描二维码"
    override val scanQrSubtitle = "订阅或 olcrtc URI"
    override val pasteLink = "粘贴链接或 URI"
    override val pasteLinkSubtitle = "订阅、olcrtc 或 sing-box 配置"
    override val importFile = "从文件导入"
    override val importFileSubtitle = "订阅、olcrtc 或 sing-box 配置"
    override val freeServers = "免费节点"
    override val freeServersSubtitle = "公共服务器列表 — 下载并过滤可用节点"
    override val freeServersLoading = "正在下载并测试免费节点…"
    override val freeServersWaitNotice = "搜索并测试服务器可能需要一些时间，请稍候…"
    override val selectAll = "全选"
    override val deselectAll = "取消全选"
    override val freeServersDisclaimer = "公共免费节点时效性较短，建议定期清理旧节点并重新添加。"
    override val freeServersSourceNotice = "节点来自 GitHub 上的公开列表，与 YPtun 开发者无关——我们不创建也不控制它们。请自行承担风险。"
    override val freeServersWarpAll = "为所有节点启用服务端 WARP"
    override val freeServersWarpAllHint = "建议为免费节点开启：流量经 Cloudflare WARP 出口，而不是直接从陌生服务器出去（更安全）。俄罗斯节点用 AmneziaWG，其余用 WireGuard；可用节点右侧云图标单独关闭。"
    override fun addSelectedServers(count: Int) = "添加所选节点 ($count)"
    override fun freeServersImported(working: Int, total: Int) = "已添加可用节点：$working / $total"
    override fun freeServersProgressText(checked: Int, total: Int, found: Int) = "已测试：$checked / $total（可用：$found）"
    override val freeServersStopKeep = "停止并显示"
    override val pingPause = "暂停"
    override val pingResume = "继续"
    override val pingRestart = "重新开始"
    override val pingPausedLabel = "已暂停"
    override fun pingProgress(done: Int, total: Int, alive: Int) = "已测试：$done / $total · 可用：$alive"
    override fun etaLeft(sec: Int) = "剩余约 " + etaText(sec, "秒", "分钟", "小时")
    override val freeServersContinue = "继续搜索"
    override fun freeServersContinueLeft(n: Int) = "继续搜索 · 剩余 $n"
    override val freeServersNothingYet = "尚未找到可用服务器"
    override val updateSubscriptionsAction = "更新订阅"
    override val updateSubscriptionsSubtitle = "刷新已导入的订阅节点"
    override val createCustomLocation = "创建自定义节点"
    override val createCustomLocationSubtitle = "输入房间、密钥、提供商和传输方式"
    override val connectionMode = "连接模式"
    override val socks5Proxy = "SOCKS5 代理"
    override val securedSocksProxy = "受保护的 SOCKS 代理"
    override val securedSocksProxySubtitle = "在自选端口上使用用户名和密码"
    override val securedSocksProxyOff = "已关闭 · 127.0.0.1:8080，无需认证"
    override val setSystemProxyTitle = "系统代理（Proxy 模式）"
    override val setSystemProxyOn = "代理写入系统设置——浏览器和应用自动使用"
    override val setSystemProxyOff = "不改动系统设置——仅在需要的应用中填写代理地址"
    override val splitTunneling = "分应用代理"
    override val routingBehavior = "分流行为"
    override val appsUsingYptun = "使用 YPtun 的应用"
    override val bypassedApps = "绕过的应用"
    override val search = "搜索"
    override val appListSection = "应用列表"
    override val endpointSection = "端点"
    override val credentialsSection = "凭据"
    override val applicationLogsTitle = "应用日志"
    override val updatesTitle = "更新"
    override fun currentVersion(v: String) = "当前版本 $v"
    override val checkInterval = "检查间隔"
    override val copyFullConfig = "复制完整配置"
    override val currentConfig = "当前配置"
    override val subscriptionsSection = "订阅"
    override val noSubscriptions = "暂无订阅"
    override val noSubscriptionsSubtitle = "导入的 HTTPS 订阅会显示在这里。"
    override val listenAddress = "监听地址"
    override val listenAddressRequired = "请填写监听地址"
    override val savingRestarts = "保存将重启当前连接"
    override val unsavedChange = "未保存的更改"
    override val port = "端口"
    override val portRequired = "请填写端口"
    override val username = "用户名"
    override val password = "密码"
    override val generatedPassword = "已生成密码"
    override val passwordRequired = "请填写密码"
    override val usernameRequired = "请填写用户名"
    override val regeneratePassword = "重新生成密码"
    override val save = "保存"
    override val share = "分享"
    override val searchApps = "搜索应用"
    override val noApps = "未找到应用"
    override val noMatchingApps = "无匹配应用"
    override val noAppsHint = "安装可启动的应用以配置分流规则。"
    override val noMatchHint = "尝试其他应用名称或包名。"
    override val noAppListNeeded = "无需应用列表"
    override val everyAppSameRoute = "所有应用走相同的 TUN 路由"
    override val lastCheck = "上次检查"
    override val notCheckedYet = "尚未检查"
    override val checkNow = "立即检查"
    override val fullTunnel = "全局隧道"
    override val localSocksProxy = "本地 SOCKS5 代理"
    override val systemVpnInterface = "系统 VPN 接口"
    override val localSocksEndpoint = "本地 SOCKS 端点"
    override val allApps = "所有应用"
    override val selectedAppsOnly = "仅选定应用"
    override val bypassSelected = "绕过选定应用"
    override val everyAppUsesYptun = "所有应用使用 YPtun"
    override val chooseAppsUseYptun = "选择使用 YPtun 的应用"
    override val chooseAppsBypass = "选择绕过 YPtun 的应用"
    override fun appsCount(n: Int) = "$n 个应用"
    override fun useYptunCount(n: Int) = "${appsCount(n)}使用 YPtun"
    override fun onlyUseYptunCount(n: Int) = "仅${appsCount(n)}使用 YPtun"
    override fun onlyCount(n: Int) = "仅${appsCount(n)}"
    override fun bypassedCount(n: Int) = "${appsCount(n)}被绕过"
    override fun bypassYptunCount(n: Int) = "${appsCount(n)}绕过 YPtun"
    override val allAppsUseYptunStatus = "所有应用使用 YPtun"
    override val noAppsSelectedStatus = "未选择应用"
    override val noAppsBypassStatus = "没有应用绕过 YPtun"
    override val selectionRequired = "必填"
    override val noBypassedAppsValue = "无绕过的应用"
    override val savedForTunMode = "已为 TUN 模式保存"
    override val appliesWhenSettingsClose = "关闭设置时生效"
    override val tunModeRoutingRule = "TUN 模式分流规则"
    override val bypassRuApps = "绕过 RU 应用"
    override val bypassRuOn = "已开启 RU 绕过"
    override val ruBypassAccuracy = "自动识别可能不准确。"
    override val ruBypassNoMatches = "没有匹配的已安装应用"
    override fun ruBypassMatchedByPackage(n: Int) = "按包名匹配到${appsCount(n)}"
    override val ruBypassNoneSelected = "未选择 RU 应用"
    override fun ruBypassAlreadySelected(n: Int) = "已选择${appsCount(n)}"
    override fun ruBypassAutoBypassed(n: Int) = "自动绕过${appsCount(n)}"
    override fun ruBypassAutoManual(auto: Int, manual: Int) = "自动 $auto · 手动 $manual"
    override val releaseChannelLabel = "发布渠道"
    override fun downloadingAsset(name: String) = "正在下载 $name……"
    override fun updateStage(step: Int, total: Int, title: String) = "第 $step/$total 步：$title"
    override val updateStageDownloadPatch = "下载补丁"
    override val updateStageDownloadInstaller = "下载安装程序"
    override val updateStageApplyPatch = "应用补丁"
    override val updateStageInstall = "安装并重启"
    override val updateStageRestart = "重启"
    override fun downloadFailed(error: String) = "下载失败：$error"
    override fun installingAsset(name: String) = "正在安装 $name"
    override fun hoursShort(n: Int) = if (n == 0) "从不" else "${n} 小时"
    override val themeColor = "主题色"
    override val elementColor = "元素颜色"
    override val textColor = "文字颜色"
    override val customColorRgb = "自定义颜色（RGB）"
    override val qrShare = "二维码 / 分享"
    override val refresh = "刷新"
    override val subscriptionWebPage = "网页"
    override val subscriptionSupport = "支持"
    override val experimental = "实验性"
    override val experimentalSubtitle = "Telemost cookies 等"
    override val privacy = "隐私"
    override val privacySubtitle = "应用向外发送的内容"
    override val providerReportTitle = "向订阅提供商报告（ProviderID）"
    override val providerReportSubtitle = "每天告知提供商该订阅正在使用"
    override val providerReportDetails = "如果提供商在订阅中添加了 providerid 响应头（Remnawave 和 Happ 面板会这样做），应用每天会向 check.happ-proxy.com/provider 发送一次请求，其中包含：提供商 ID、设备标识（HWID）、应用 ID、系统及其版本、设备型号和应用版本。没有此报告订阅也能正常使用。关闭后根本不会发送该请求。刷新订阅时，应用仍会向面板提供设备信息，面板需要这些信息来限制设备数量。"
    override val experimentalUnlocked = "已解锁实验性设置"
    override val legacyUi = "旧版界面"
    override val legacyUiSubtitle = "设置、主屏幕和服务器页面的旧版外观"
    override val hideSshInstall = "隐藏 SSH 自动安装"
    override val hideSshInstallSubtitle = "从服务器页面移除 VPS 安装按钮"
    override val hideSessionButton = "隐藏“会话”按钮"
    override val hideSessionButtonSubtitle = "从主屏幕移除“会话”按钮"
    override val sessionTitle = "会话"
    override val sessionSubtitleExit = "出站连接信息"
    override val sessionProvider = "服务商"
    override val sessionCountry = "国家"
    override val sessionCity = "城市"
    override val sessionRegion = "地区"
    override val sessionLatitude = "纬度"
    override val sessionLongitude = "经度"
    override val sessionNote = "您的 IP 地址是您连接互联网的唯一标识，类似信件上的回邮地址。仅在打开此窗口时才会请求数据。"
    override val sessionFailed = "无法获取数据，请检查连接"
    override val sessionShowIngress = "显示更多（入站连接）"
    override val sessionHideIngress = "隐藏入站连接"
    override val sessionIngressTitle = "入站连接"
    override val sessionIngressServer = "服务器"
    override val sessionIngressPort = "端口"
    override val sessionIngressProtocol = "协议"
    override val sessionIngressTransport = "传输方式"
    override val sessionIngressWarp = "WARP 模式"
    override val sessionIngressNote = "设备首先建立连接的入口节点。"
    override val speedTestTitle = "速度测试"
    override val speedTestSubtitle = "检查您的互联网连接"
    override val speedTestAgain = "重新测试"
    override val speedPing = "延迟"
    override val speedDownload = "下载"
    override val speedUpload = "上传"
    override val speedMbps = "Mbit/s"
    override val speedMs = "毫秒"
    override val speedTestFailed = "测试失败，请检查连接"
    override val notifSpeed = "通知栏显示速度"
    override val notifSpeedSubtitle = "在通知栏显示下载 ↓ 和上传 ↑"

    override val notifPingTitle = "通知栏显示延迟"

    override val notifPingSubtitle = "开启：延迟单独一行显示在速度上方。关闭：显示在服务器名称之后"

    override val notifPingWord = "延迟"

    override val notifPingSourceTitle = "延迟来源"

    override val notifPingSourceLast = "最近一次（手动测得）"

    override val notifPingSourceAuto = "通过隧道自动测量"

    override val notifPingIntervalLabel = "每隔多少分钟"
    override val speedOnHomeTitle = "主屏幕显示速度"
    override val speedOnHomeSubtitle = "在所选配置下方显示 ↓ 和 ↑"
    override val roomsInNotifTitle = "通知中显示房间 / 服务器"
    override val roomsInNotifSubtitle = "显示房间（olcRTC 多房间）或服务器（VK-TURN freeturn 多服务器）的「已连接/总数」"
    override val notifySubExpiryTitle = "订阅到期提醒"
    override val notifySubExpirySubtitle = "在订阅结束前几天发送本地通知。"
    override val panelAnnouncementsTitle = "面板公告"
    override val panelAnnouncementsSubtitle = "当面板所有者发送公告时显示系统通知。"
    override val vpsAutoInstallTitle = "在 VPS 上自动安装"
    override val vpsAutoInstallSubtitle = "将引擎部署到 VPS。"
    override val hideEndpointWhenDescriptionTitle = "有描述时隐藏 IP 和协议"
    override val hideEndpointWhenDescriptionSubtitle = "如果位置有描述，则在连接点显示描述而非协议和 IP。"
    override val twoColumnLayoutTitle = "配置双列布局"
    override val twoColumnLayoutSubtitle = "在主屏幕上以双列网格显示配置列表。"
    override val showSubscriptionExpiryTitle = "显示订阅到期"
    override val showSubscriptionExpirySubtitle = "在刷新日期下方显示“至 dd.mm.yyyy”"
    override val showSubscriptionDescriptionTitle = "显示订阅说明"
    override val showSubscriptionDescriptionSubtitle = "在订阅名称下方显示面板文本（announce）"
    override val subscriptionDescriptionLinesTitle = "订阅说明行数"
    override val subscriptionDescriptionLinesUnlimited = "不限"
    override val showSubscriptionIconsTitle = "显示订阅图标"
    override val showSubscriptionIconsSubtitle = "在订阅名称左侧显示面板图标"
    override val subscriptionUserAgentLabel = "订阅 User-Agent"
    override val subscriptionUserAgentSubtitle = "应用向订阅面板请求时自称什么。默认发两次请求：主请求以 YPtun 身份（名称和链接更干净），第二次以 Happ/1.0 身份（获取服务器的 FakeDNS 配置，并在面板拒绝 YPtun 时作为备用）。“Happ”只发一次请求，身份为 Happ/1.0。“YPtun”只发一次请求，应用完全不冒充 Happ（面板不会提供 FakeDNS）。“v2rayTun”只发一次请求，身份为 v2raytun/<平台>。"
    override val uaModeBoth = "Happ + YPtun（默认）"
    override val uaModeHapp = "Happ"
    override val uaModeYptun = "YPtun"
    override val uaModeV2raytun = "v2rayTun"
    override val sendDeviceInfoTitle = "向订阅发送设备数据"
    override val sendDeviceInfoSubtitle = "HWID、应用 ID、系统和设备型号：面板需要它们来限制设备数量"
    override val globalEngineLabel = "VLESS 内核（全局）"
    override val globalEngineSubtitle = "当服务器设置为“自动”时，VLESS 类传输使用的内核。每服务器的选择会覆盖此项。xhttp 始终使用 Xray。"
    override val globalEngineAuto = "自动"
    override val telemostCookiesDescription =
        "已登录 Yandex 账号的 cookies（Cookie 头，例如 " +
            "“Session_id=…; yandexuid=…”）— 用于私密会议。Android 上无法将自定义内核作为独立二进制启动，" +
            "因此此功能已内置于标准内核中。"
    override val useTelemostCookies = "使用 Telemost cookies"
    override val useTelemostCookiesSubtitle = "连接 Telemost 时附带 cookies"
    override val hideTunTitle = "隐藏 tun0 接口（root）"
    override val hideTunSubtitle = "安装一个 Zygisk 模块，向其他应用隐藏 VPN 接口。需要 root（Magisk）并重启。"
    override val hideTunDisclaimer = "警告：此功能使用 root 权限（su）。对于因使用 root 导致的任何损坏、数据丢失或设备损害，软件作者概不负责。"
    override val hideModuleRebootTitle = "需要重启"
    override val hideModuleRebootMessage = "隐藏模块已安装。需要重启后隐藏才会生效。现在重启吗？"
    override val rebootNow = "重启"
    override val rebootLater = "稍后"
    override val hideModuleInstalled = "隐藏模块已安装"
    override val hideModuleActive = "隐藏已生效"
    override val hideModuleFailed = "无法安装模块（需要 root + Zygisk）"
    override val hideModuleDisabled = "隐藏已禁用（重启后生效）"
    override val shareHotspotTitle = "通过热点共享 VPN（root）"
    override val shareHotspotSubtitle = "将连接到你热点的设备经 VPN 转发。开启热点并连接 VPN。需要 root。"
    override val shareHotspotDisclaimer = "警告：此功能使用 root 权限（su）并修改路由/iptables 规则。软件作者对任何损坏概不负责。"
    override val rootGranted = "已获得 root 权限"
    override val rootDenied = "root 权限被拒绝"
    override val telemostCookieHeader = "Telemost Cookie 头"
    override val cookiesLoaded = "Cookies 已加载"
    override val cookiesReadFailed = "无法读取文件"
    override val loadFromFile = "从文件加载（cookies.txt）"
    override val notifConnected = "已连接"
    override fun notifConnectedMode(mode: String) = "$mode 已连接"
    override val notifWaitingNetwork = "等待网络……"
    override val notifReconnecting = "正在重连……"
    override val notifWaitingTransport = "等待传输……"
    override val notifConnecting = "正在连接……"
    override val notifAddLocation = "请先添加节点"
    override val notifAddProxy = "请先添加代理"
    override val notifAddVkLink = "请先添加 VK 通话链接"
    override val notifConnectionFailed = "连接失败"
    override val notifTunnelFailed = "隧道失败"
    override val notifVpnTunnelError = "VPN 隧道错误"
    override val notifSplitTunnelError = "分应用代理错误"
    override val notifStop = "停止"
    override val notifVkCaptcha = "VK 要求验证码 — 点按解决"

    override val widgetDisconnected = "已断开"
    override val widgetNoLocation = "未选择服务器"
    override val widgetSettingsTitle = "小组件外观"
    override val widgetTheme = "主题"
    override val widgetThemeDark = "深色"
    override val widgetThemeLight = "浅色"
    override val widgetThemeTransparent = "透明"
    override val widgetOpacity = "背景不透明度"
    override val widgetCorners = "圆角"
    override val widgetCornersSmall = "小"
    override val widgetCornersMedium = "中"
    override val widgetCornersRound = "圆形"
    override val widgetAccent = "强调色"
    override val widgetShowSpeed = "显示速度"
    override val widgetShowControls = "自动与 ‹ › 按钮"
    override val widgetDone = "完成"
    override val vkCaptchaTitle = "VK 验证码"
    override fun proxyManualSetup(httpHostPort: String) =
        "没有 GNOME/KDE，无法自动设置系统代理 — 请在浏览器中填写 HTTP 代理 $httpHostPort"
    override val noFileSelected = "未选择文件"
    override val qrImported = "二维码已导入"
    override val importedFromLink = "已从链接导入"
    override val qrNotRecognized = "该图片中未找到二维码"
    override fun cannotOpenFilePicker(msg: String) = "无法打开文件选择器：$msg"
    override val configCopied = "配置已复制"
    override val copied = "已复制"
    override val qrTooLarge = "配置过大，无法生成二维码。请改用复制或分享。"
    override val shareScanOrCopy = "扫描二维码或复制链接"
    override val closeAction = "关闭"
    override val adminRightsTitle = "管理员权限"
    override val tunNeedsAdminBody = "隧道模式会创建网络适配器并修改路由表，需要管理员权限。YPtun 将重新启动并请求权限。代理模式无需权限。"
    override val restartAsAdmin = "重新启动"
    override val otherVpnDetectedTitle = "检测到其他 VPN"
    override fun otherVpnDetectedBody(names: String) =
        "似乎已有其他 VPN 客户端正在运行（$names）。它占用网络适配器，可能导致本次连接无法建立。要结束它吗？"
    override val closeOtherVpn = "结束并连接"
    override val connectAnyway = "仍然连接"
    override val vkCallLink = "VK 通话链接"
    override fun vkCallLinkBody(name: String) =
        "为“$name”粘贴你的 VK Calls 加入链接。可以粘贴多个链接 " +
            "（每行一个），将隧道分散到多个通话中以提升速度。"
    override val next = "下一步"
    override val later = "稍后"
    override val download = "下载"
    override val updateAvailable = "有可用更新"
    override val sizeUnknown = "大小未知"
    override val noLogEntries = "无记录"
    override fun logEntriesCount(n: Int) = "$n 条记录"
    override val locationSettingsTitle = "节点设置"
    override val lockedLocationNotice = "此连接来自加密订阅：地址、令牌和密钥均已隐藏，无法复制。可在列表中将其删除。"
    override val settingsSearchHint = "搜索设置"
    override val settingsSearchEmpty = "未找到"
    override val proxyLinkOrConfig = "代理链接或配置"
    override val proxyLink = "代理链接"
    override val fieldName = "名称"
    override val locationNamePlaceholder = "节点名称"
    override val engineSection = "内核"
    override val proxySection = "代理"
    override val proxySectionSubtitle =
        "粘贴 vless/vmess/trojan/ss 链接、AmneziaWG 配置或 sing-box 出站 JSON"
    override val mainProxySection = "主代理"
    override val additionalProxySection = "第二代理"
    override val additionalProxySubtitle =
        "在主代理之上：流量 → 主代理 → 此代理"
    override val enableAdditionalProxy = "附加代理（级联）"
    override val secondProxySameAsMain =
        "这与主代理是同一台服务器——级联到自身没有意义"
    override val enableWarp = "启用 WARP"
    override val warpModeSection = "WARP 连接端"
    override val warpModeClient = "客户端"
    override val warpModeServer = "服务端"
    override val warpModeClientSubtitle = "先连接 WARP → 再连接 VLESS"
    override val warpModeServerSubtitle = "先连接 VLESS → 通过 WARP 出口"
    override val warpProtocolSection = "WARP 协议"
    override val warpProtocolWg = "WireGuard"
    override val warpProtocolAwg = "AmneziaWG"
    override val warpProtocolWgSubtitle = "普通 WireGuard（Cloudflare 官方注册），部分运营商 DPI 会拦截"
    override val warpProtocolAwgSubtitle = "带混淆的 AmneziaWG，WireGuard 被封锁时仍可用"
    override val warpResetConfigButton = "重新生成 WARP 配置"
    override val warpResetConfigSuccess = "WARP 配置已重置，下次连接时将生成全新配置"
    override val freeturnTransportSection = "Freeturn 传输"
    override val freeturnTransportSubtitle = "VK TURN 中继端点与混淆"
    override val wireguardSubtitle = "sing-box 经本地 freeturn 监听器拨号的隧道"
    override val proxyOverVkturn = "经 VK-TURN 的代理（可选）"
    override val proxyOverVkturnSubtitle =
        "在 WireGuard 隧道之上级联 vless/vmess/trojan/ss 代理"
    override val enableProxy = "启用代理"
    override val vkCallLinksSection = "VK 通话链接"
    override val vkCallLinksSubtitle =
        "个人 VK Calls 加入链接（必填）。最多添加 5 个 — 每个额外通话 " +
            "都会增加带宽（隧道会分散到这些通话上）。"
    override fun vkCallLinkNumbered(n: Int) = "VK 通话链接 $n（可选）"
    override val additionalCalls = "额外通话"
    override val coreSection = "内核"
    override val coreSubtitle = "自动：xhttp 选 Xray，否则选 sing-box"
    override val coreSubtitleXrayOnly = "xhttp — 仅 Xray，sing-box 不可用"
    override val connectionType = "连接类型"
    override val vp8Options = "VP8 选项"
    override val vp8OptionsSubtitle = "微调流性能"
    override fun subscriptionsUpdatedCount(n: Int) = "已更新订阅：$n"
    override val subscriptionsUpdated = "订阅已更新"
    override val subscriptionsUpdateFailed = "订阅更新失败 — 请检查网络连接"
    override val subscriptionDeleted = "订阅已删除"
    override val subscriptionsDeleted = "订阅已删除"
    override val configsDeleted = "配置已删除"
    override val customLocations = "自定义节点"
    override val addRelaySetup = "添加中继设置"
    override val importHint = "扫描二维码、粘贴 URI 或导入文件"
    override val importedFromClipboard = "已从剪贴板导入"
    override val pingOffline = "离线"
    override val pingOnline = "在线"
    override val pingChecking = "检查中……"
    override val pingVerify = "点击以验证可达性"
    override val connectivityCheck = "连通性检查"
    override val pingSettings = "延迟测试"
    override val pingSettingsSubtitle = "方式、线程、超时、精度"
    override val pingMethod = "测试方法"
    override val pingTarget = "测试目标站点"
    override val pingTargetHint = "例如 https://google.com"
    override val savePingResultsTitle = "保存测试结果"
    override val savePingResultsSubtitle =
        "重新打开应用时再次显示上次结果"
    override val showAliveCountTitle = "可达服务器计数"
    override val showAliveCountSubtitle =
        "在订阅标题中显示上次测试的“可用/总数”"
    override val showPingControlsTitle = "测试暂停与进度"
    override val showPingControlsSubtitle =
        "测试时显示暂停/停止按钮，并在订阅下方显示“已测试 N / M”"
    override val appearanceTitle = "外观"
    override val appearanceSubtitle = "应用图标"
    override val appIconHint = "桌面图标会在几秒后更换。如果启动器保留了旧图标或图标消失，请重新把应用添加到桌面。"
    override val appIconWithCat = "有猫"
    override val appIconNoCat = "无猫"
    override val appIconNames = listOf("经典", "海洋", "日落", "薄荷", "紫罗兰", "金色", "天空", "霓虹", "阳光", "浅色")
    override val pingTimeoutTitle = "测试超时"
    override val pingTimeoutSubtitle = "等待服务器响应的最长时间（2–15 秒）"
    override val pingPrecisionTitle = "测试精度"
    override val pingPrecisionSubtitle = "测量次数：显示其中最快的时间。首次无响应的服务器不会重复测量。"
    override val pingPrecisionSingle = "单次"
    override val pingPrecisionDouble = "双次"
    override val pingPrecisionTriple = "三次"
    override fun secondsShort(n: Int) = "${n} 秒"
    override val freeServersLimitTitle = "免费节点上限"
    override val freeServersLimitSubtitle = "“免费节点”最多取多少个：按来源优先级取前 N 个。越多，检测越久。"
    override val freeServersLimitUnlimited = "不限"
    override val freeServersToBackground = "收起"
    override val freeServersPagesTitle = "来源：GitHub Page"
    override val freeServersPagesSubtitle = "免费节点取自统一列表（从 GitHub 汇总最多 20000 条 vless 链接，每小时更新）。关闭 — 使用内置来源"
    override val pingThreadsTitle = "测试线程"
    override val pingThreadsSubtitle = "同时测试多少个节点（1–30）— 测速和自动连接共用"
    override val pingModeAuto = "自动"
    override val pingModeTcp = "TCP"
    override val pingModeIcmp = "ICMP"
    override val pingModeProxyGet = "经代理 GET"
    override val pingModeProxyHead = "经代理 HEAD"
    override val pingResultLabel = "测试结果"
    override val pingResultTime = "时间"
    override val pingResultIcon = "图标"
    override val pingResultBoth = "图标和数值"
    override val scanQrTitle = "扫描二维码"
    override val readyToScan = "准备扫描"
    override val subscriptionOrLocationUri = "订阅或节点 URI"
    override val cameraPermissionDenied = "相机权限被拒绝"
    override val cameraUnavailable = "相机不可用"
    override val upToDate = "YPtun 已是最新"
    override fun latestAlreadyDownloaded(channel: String) = "最新的 $channel 已下载"
    override fun channelUpdateAvailable(channel: String, version: String) = "$channel 有可用更新：$version"
    override fun checkingChannel(channel: String) = "正在检查 $channel……"
    override val updateServiceUnavailable = "更新服务不可用"
    override val updateCheckFailed = "更新检查失败"
    override val allowInstallUpdates = "允许 YPtun 安装更新，然后再次点击下载"
    override val locationQr = "节点二维码"
    override val subscriptionQr = "订阅二维码"
    override val subscriptionUpdated = "订阅已更新"
    override val subscriptionNotUpdated = "订阅未更新"
    override fun subscriptionExpiry(dateTime: String, daysLeft: Long) =
        if (daysLeft < 0) "已于 $dateTime 过期" else "至 $dateTime"
    override fun subscriptionEvery(hours: Int) = "每 ${hours} 小时更新"
    override fun subscriptionUpdatedAt(dateTime: String) = "$dateTime 更新"
    override fun subscriptionUntil(date: String) = "至 $date"
    override val subscriptionExpiringSoon = "订阅即将到期"
    override fun subscriptionExpiryFull(dateTime: String, daysLeft: Long) = when {
        daysLeft < 0 -> "已于 $dateTime 过期"
        daysLeft == 0L -> "至 $dateTime · 今天"
        else -> "至 $dateTime · 剩 $daysLeft 天"
    }
    override val updateBannerTitle = "有可用更新"
    override val updateBannerAction = "更新"
    override val updateManual = "从 GitHub 下载"
    override val addLocationFirst = "请先添加节点"
    override val completeActiveLocationFirst = "请先完善当前节点"
    override val addValidLocationFirst = "请先添加有效节点"
    override val encryptionKey = "加密密钥"
    override val serverHost = "服务器地址"
    override val transportToRelay = "传输方式（到 TURN 中继）"
    override val modeTunnelPayload = "模式（隧道载荷）"
    override val obfuscationProfile = "混淆方案"
    override val obfuscationKey = "混淆密钥"
    override val streamsParallel = "流（并行中继）"
    override val privateKey = "私钥"
    override val peerPublicKey = "对端公钥"
    override val addressField = "地址"
    override val listenPort = "监听端口"
    override val allowedIps = "允许的 IP"
    override val muxMultiplex = "Mux（多路复用）"
    override val muxProtocol = "Mux 协议"
    override val maxStreamsField = "最大流数"
    override val sniffDestination = "嗅探目标"
    override val tlsFragmentXray = "TLS 分片（反 DPI，Xray）"
    override val coreAuto = "自动"
    override fun advancedCoreSettings(core: String) = "$core 高级设置"
    override val settingsSectionConnection = "连接"
    override val notificationsSettingsTitle = "通知"
    override val notificationsSettingsSubtitle = "通知栏中的速度和延迟、订阅到期"
    override val advancedSettingsTitle = "高级"
    override val advancedSettingsSubtitle = "VLESS 引擎、URL 方案、配置编辑"
    override val aboutTitle = "关于"
    override val aboutSubtitle = "更新、日志、帮助"
    override val coreVersionsLabel = "核心版本"
    override val themeSection = "主题"
    override val startupSection = "行为"
    override val alwaysRunAsAdminTitle = "始终以管理员权限运行"
    override val alwaysRunAsAdminSubtitle = "每次在 Windows 启动时请求 UAC 权限 — 用于 TUN、Zapret Root 和 ALT 测试"
    override val alwaysRunAsAdminActiveSubtitle = "当前正以管理员权限运行 — 每次启动都会保持请求"
    override val alwaysRunAsAdminDeclined = "管理员权限请求已取消"
    override val homeButtonsSection = "按钮"
    override val homeListSection = "配置列表"
    override val homeSubscriptionsSection = "订阅"
    override val listViewTitle = "列表视图"
    override val listViewSubtitle = "主屏幕和服务器列表的外观"
    override val deletionSection = "删除"
    override val pingSettingsTitle = "延迟测试设置"
    override val pingSpeedSection = "测试速度"
    override val menuCleanupSection = "清理"
    override val settingsSectionApp = "应用"
    override val settingsSectionMore = "更多"
    override val notificationVpnSection = "VPN 通知"
    override val advancedConfigsSection = "配置与链接"
    override val helpSection = "帮助"
    override val deviceSection = "设备"
    override val addTitle = "添加"
    override val addLinkLabel = "链接、密钥或配置"
    override val addPaste = "粘贴"
    override val addLinkHint = "支持 Xray/sing-box JSON、AmneziaWG、OpenVPN .ovpn 或链接（每行一个）"
    override val addButton = "添加"
    override val addFromQr = "二维码"
    override val addFromFile = "从文件"
    override val addNoSubscriptionSection = "没有订阅？"
    override val addFreeServersSubtitle = "从公开列表中找出可用的"
    override val addManualTitle = "手动创建"
    override val addManualSubtitle = "olcRTC、VK-TURN、Turnable、WireGuard 等"
    override val addDetectedJson = "JSON 配置"
    override val freeServersHowMany = "检查数量"
    override val freeServersSourceSection = "来源"
    override val freeServersFind = "查找服务器"
    override val manualIntro = "选择流量的通道。所选类型的字段在下一步填写。"
    override val manualViaServices = "通过通话和服务"
    override val manualOwnServer = "自己的服务器"
    override val manualLinkNote = "VLESS、VMess、Trojan、Shadowsocks 和 Hysteria2 通过链接添加——请在上一页粘贴。"
    override val engineStealthName = "olcRTC"
    override val engineStealthDesc = "通过视频通话房间的隧道：Telemost、Jazz、MTS Link、DION、Kontur Talk、VK Calls、Jitsi"
    override val engineChainName = "olcRTC + 代理"
    override val engineChainDesc = "你的代理在 olcRTC 隧道内"
    override val engineVkTurnDesc = "通过 VK 通话 TURN 服务器的 WireGuard"
    override val engineOpenFluxDesc = "通过 Yandex 文档或 MAX 通话到你自己的节点"
    override val engineWireguardDesc = ".conf 文件或手动填写密钥"
    override val engineSnolcDesc = "到你自己节点的加密 TCP 隧道"
    override val engineMasterDnsDesc = "通过 DNS 查询的隧道——仅 DNS 可用时"
    override val engineStandardName = "直连代理"
    override val engineStandardDesc = "VLESS、VMess、Trojan、Shadowsocks——来自链接或订阅"
    override val engineGroupProxy = "代理"
    override val engineTypeTitle = "连接类型"
    override val howToConnectSection = "连接方式"
    override val extraProtectionSection = "额外保护"
    override val warpSubtitle = "通过 Cloudflare WARP 访问互联网"
    override val autoInstallTitle = "在 VPS 上安装服务器"
    override val autoInstallText = "我们会通过 SSH 连接你的 VPS，安装服务器并自动填写下面的字段。只需要 IP 和密码。"
    override val autoInstallButton = "安装到 VPS"
    override val autoInstallOrManual = "或手动填写下面的字段"
    override val deleteLocationButton = "删除服务器"
    override val subscriptionActionRefresh = "更新"
    override val subscriptionActionShare = "分享"
    override val subscriptionActionPanel = "面板"
    override val subscriptionForAllServers = "适用于订阅的所有服务器"
    override fun addDetectedMany(n: Int) = "链接：$n"
    override fun addDetectedSubscription(host: String) = if (host.isBlank()) "订阅" else "订阅 · $host"
    override fun addDetectedKey(proto: String) = "$proto 密钥"
    override fun addDetectedConfig(kind: String) = "$kind 配置"
    override fun subscriptionExpiresIn(date: String, days: Long) = if (days < 0) "已于 $date 到期" else "至 $date · 剩余 $days 天"
    override fun subscriptionServersCount(total: Int, alive: Int?) = "服务器：$total" + (alive?.let { " · 响应 $it" } ?: "")
}
