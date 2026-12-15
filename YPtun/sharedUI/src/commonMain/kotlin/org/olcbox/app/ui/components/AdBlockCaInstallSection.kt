package org.olcbox.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Platform-specific UI card for installing and verifying the local root CA used by
 * [org.olcbox.app.data.model.AdBlockLevel.MaxPlus] (root-free HTTPS ad filtering).
 */
@Composable
expect fun AdBlockCaInstallSection(modifier: Modifier = Modifier)
