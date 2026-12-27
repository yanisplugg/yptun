package org.olcbox.app.ui.features.locations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.ui.components.SettingsCaption
import org.olcbox.app.ui.components.SettingsCard
import org.olcbox.app.ui.components.SettingsCardToggle

/**
 * Hand-made SSTP configuration (Secure Socket Tunneling Protocol):
 * every parameter of the SSTP server as a manual form. [onEdit] applies changes
 * to the current profile.
 */
@Composable
internal fun SstpEditor(proxy: ProxyProfile?, enabled: Boolean, onEdit: ((ProxyProfile) -> ProxyProfile) -> Unit) {
    val p = proxy ?: ProxyProfile(type = ProxyProfile.TYPE_SSTP, serverPort = 443)
    val s = org.olcbox.app.ui.i18n.LocalStrings.current

    @Composable
    fun field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Text, placeholder: String = "", set: (ProxyProfile, String) -> ProxyProfile) {
        OutlinedTextField(
            value = value,
            onValueChange = { v -> onEdit { set(it, v.trim()) } },
            label = { Text(label) },
            placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingsCaption(s.edManualSetupFmt.replace("%s", "SSTP"))
        SettingsCard {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                field(s.edServerAddress, p.server, KeyboardType.Uri, placeholder = "vpn.example.com") { x, v ->
                    val cleaned = if (v.contains("://") || v.contains('/')) {
                        org.olcbox.app.vpn.SstpConfigJson.sanitizeServerHost(v)
                    } else v
                    x.copy(server = cleaned)
                }
                field(s.edPort, p.serverPort.takeIf { it > 0 }?.toString().orEmpty(), KeyboardType.Number, placeholder = "443") { x, v ->
                    x.copy(serverPort = v.filter(Char::isDigit).take(5).toIntOrNull() ?: 0)
                }
                field(s.edUsername, p.username, placeholder = "username") { x, v -> x.copy(username = v) }
                field(s.edPassword, p.password, KeyboardType.Password, placeholder = "password") { x, v -> x.copy(password = v) }
                field("SNI (Server Name Indication)", p.sni, placeholder = s.edSniDefaultHost) { x, v -> x.copy(sni = v) }
            }
            SettingsCardToggle(
                title = s.edAllowInsecureTitle,
                subtitle = s.edAllowInsecureSubtitle,
                checked = p.allowInsecure,
                enabled = enabled,
                onCheckedChange = { on -> onEdit { it.copy(allowInsecure = on) } },
            )
        }
    }
}

/** Check whether this proxy profile represents a manually editable SSTP configuration. */
internal fun ProxyProfile?.isManuallyEditableSstp(): Boolean =
    this?.type == ProxyProfile.TYPE_SSTP && rawXrayConfig.isNullOrBlank() && rawOutbound.isNullOrBlank()
