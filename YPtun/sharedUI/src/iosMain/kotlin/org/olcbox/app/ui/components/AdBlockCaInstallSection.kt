package org.olcbox.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun AdBlockCaInstallSection(modifier: Modifier) {
    // iOS NetworkExtension runs in a separate sandbox without in-process MITM.
}
