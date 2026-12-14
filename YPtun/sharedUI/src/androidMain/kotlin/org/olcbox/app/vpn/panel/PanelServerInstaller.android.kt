package org.olcbox.app.vpn.panel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun rememberPanelServerInstaller(): PanelServerInstaller = remember { SshPanelServerInstaller() }
