package org.olcbox.app.vpn.panel

import androidx.compose.runtime.Composable

@Composable
actual fun rememberPanelServerInstaller(): PanelServerInstaller = UnsupportedPanelServerInstaller

private object UnsupportedPanelServerInstaller : PanelServerInstaller {
    override suspend fun install(options: PanelInstallOptions, onLog: (String) -> Unit) =
        Result.failure<PanelInstallResult>(UnsupportedOperationException("Установка панели по SSH недоступна на macOS"))
}
