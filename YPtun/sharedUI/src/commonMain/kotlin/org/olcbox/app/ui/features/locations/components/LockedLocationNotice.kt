package org.olcbox.app.ui.features.locations.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.olcbox.app.data.model.LockedVkSettingsOverride
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.ui.components.VkTurnAccountCard
import org.olcbox.app.ui.i18n.LocalStrings

/**
 * Settings of a location from an encrypted subscription: never exposes its address, token or key,
 * while still allowing client-side VK-TURN preferences (VK authorization, call link, auto-creation,
 * VK Teams / qWDTT modes, streams, auto-captcha).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LockedLocationNotice(
    name: String,
    onBack: () -> Unit,
    vkLink: String? = null,
    onSaveVkLink: (String) -> Unit = {},
    vkturn: VkTurnConfig? = null,
    onSaveVkSettings: (String, LockedVkSettingsOverride) -> Unit = { link, _ -> onSaveVkLink(link) },
) {
    val s = LocalStrings.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(name) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(s.lockedLocationNotice)
            val initialLink = vkturn?.vkLink ?: vkLink
            if (initialLink != null) {
                var text by remember(initialLink) { mutableStateOf(initialLink) }
                var autoCreateCall by remember(vkturn) { mutableStateOf(vkturn?.vkAutoCreateCall ?: true) }
                var authMode by remember(vkturn) { mutableStateOf(vkturn?.wdttPlus?.authMode?.trim()?.lowercase().orEmpty()) }
                var rawMode by remember(vkturn) { mutableStateOf(vkturn?.wdttPlus?.rawMode ?: false) }
                var obfsVideo by remember(vkturn) { mutableStateOf(vkturn?.wdttPlus?.obfsVideo ?: false) }
                var turnTcp by remember(vkturn) { mutableStateOf(vkturn?.wdttPlus?.rtNetworkMode ?: false) }
                var autoCaptcha by remember(vkturn) { mutableStateOf(vkturn?.autoCaptcha ?: true) }
                var streamsText by remember(vkturn) { mutableStateOf((vkturn?.streams ?: 0).toString()) }

                Spacer(Modifier.height(20.dp))
                VkTurnAccountCard()

                val usesWdtt = vkturn?.usesWdtt() == true
                val usesTurnable = vkturn?.usesTurnable() == true
                val usesCsqtt = vkturn?.usesCsqtt() == true
                val isWorkspace = vkturn != null && !usesWdtt && !usesCsqtt &&
                    vkturn.uri.startsWith("freeturn://workspace", ignoreCase = true)
                val canAutoCall = vkturn != null && !usesTurnable && !usesCsqtt && !isWorkspace &&
                    (!usesWdtt || authMode in setOf("", "account"))

                if (!usesTurnable) {
                    Spacer(Modifier.height(16.dp))
                    Text(s.vkCallLinksSection, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        placeholder = {
                            Text(if (isWorkspace) "https://calls.myteam.mail.ru/join/…" else "https://vk.com/call/join/…")
                        },
                        supportingText = {
                            Text(
                                when {
                                    canAutoCall && autoCreateCall ->
                                        "Если выполнен вход в VK, звонок создастся автоматически (поле можно оставить пустым)."
                                    usesWdtt && authMode == "teams" ->
                                        "Необязательно для VK Teams (оставьте пустым или укажите ссылку для резервного режима)."
                                    else -> s.vkCallLinksSubtitle
                                }
                            )
                        },
                    )
                }

                if (canAutoCall) {
                    Spacer(Modifier.height(12.dp))
                    LockedSwitchRow(
                        label = "Автосоздание звонка VK (при авторизации)",
                        checked = autoCreateCall,
                        onCheckedChange = { autoCreateCall = it },
                    )
                }

                if (usesWdtt) {
                    Spacer(Modifier.height(16.dp))
                    Text("Режим авторизации VK (qWDTT)", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    val authModes = listOf(
                        "" to "Авто",
                        "teams" to "VK Teams",
                        "account" to "Аккаунт VK",
                        "anonymous" to "Анонимно",
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        authModes.forEach { (mode, label) ->
                            FilterChip(
                                selected = authMode == mode,
                                onClick = { authMode = mode },
                                label = { Text(label) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    LockedSwitchRow(
                        label = "Raw-режим (SOCKS5 без WireGuard)",
                        checked = rawMode,
                        onCheckedChange = { rawMode = it },
                    )
                    LockedSwitchRow(
                        label = "Видео-обфускация (по умолчанию аудио)",
                        checked = obfsVideo,
                        onCheckedChange = { obfsVideo = it },
                    )
                    LockedSwitchRow(
                        label = "TURN через TCP (вместо UDP)",
                        checked = turnTcp,
                        onCheckedChange = { turnTcp = it },
                    )
                } else if (vkturn != null && !usesTurnable && !usesCsqtt) {
                    Spacer(Modifier.height(12.dp))
                    LockedSwitchRow(
                        label = "Авто-решение капчи VK",
                        checked = autoCaptcha,
                        onCheckedChange = { autoCaptcha = it },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = streamsText,
                        onValueChange = { v -> streamsText = v.filter { it.isDigit() }.take(3) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Потоки TURN (0 = авто)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }

                val parsedStreams = (streamsText.toIntOrNull() ?: (vkturn?.streams ?: 0)).coerceIn(0, 64)
                val changed = text.trim() != initialLink.trim() || (
                    vkturn != null && (
                        autoCreateCall != vkturn.vkAutoCreateCall ||
                            (usesWdtt && (
                                authMode != vkturn.wdttPlus.authMode.trim().lowercase() ||
                                    rawMode != vkturn.wdttPlus.rawMode ||
                                    obfsVideo != vkturn.wdttPlus.obfsVideo ||
                                    turnTcp != vkturn.wdttPlus.rtNetworkMode
                                )) ||
                            (!usesWdtt && !usesTurnable && !usesCsqtt && (
                                autoCaptcha != vkturn.autoCaptcha ||
                                    parsedStreams != vkturn.streams
                                ))
                        )
                    )

                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        if (vkturn != null) {
                            onSaveVkSettings(
                                text,
                                LockedVkSettingsOverride(
                                    vkAutoCreateCall = autoCreateCall,
                                    wdttAuthMode = if (usesWdtt) authMode else null,
                                    wdttRawMode = if (usesWdtt) rawMode else null,
                                    wdttObfsVideo = if (usesWdtt) obfsVideo else null,
                                    wdttTurnTcp = if (usesWdtt) turnTcp else null,
                                    autoCaptcha = if (!usesWdtt && !usesTurnable && !usesCsqtt) autoCaptcha else null,
                                    streams = if (!usesWdtt && !usesTurnable && !usesCsqtt) parsedStreams else null,
                                ),
                            )
                        } else {
                            onSaveVkLink(text)
                        }
                    },
                    enabled = changed,
                ) {
                    Text(s.save)
                }
            }
        }
    }
}

@Composable
private fun LockedSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
