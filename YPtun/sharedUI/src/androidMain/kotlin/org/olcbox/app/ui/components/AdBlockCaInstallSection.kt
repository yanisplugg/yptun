package org.olcbox.app.ui.components

import android.content.Intent
import android.security.KeyChain
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.olcbox.app.vpn.adblock.AdBlockCaStore
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

@Composable
actual fun AdBlockCaInstallSection(modifier: Modifier) {
    val context = LocalContext.current
    val store = remember(context) {
        AdBlockCaStore(File(context.filesDir, "adblock_ca"))
    }
    var isTrusted by remember(store) { mutableStateOf(checkAndroidCaTrusted(store)) }
    var statusNote by remember { mutableStateOf<String?>(null) }

    val installLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        isTrusted = checkAndroidCaTrusted(store)
        statusNote = if (isTrusted) {
            "Сертификат установлен и доверен системой."
        } else {
            "Если установка не завершилась, откройте Настройки -> Безопасность -> Шифрование и учетные данные -> Установить сертификат -> Сертификат ЦС и выберите ${store.caPemFile().name}."
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isTrusted) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isTrusted) "Сертификат установлен — Максимальный+ готов" else "Зачем нужен сертификат для Максимальный+",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (isTrusted) {
                            "Теперь YPtun может вырезать рекламу даже внутри зашифрованных страниц и видео (YouTube, сайты, баннеры), а не только блокировать рекламные домены. Банки и приложения с собственной защитой обходятся автоматически."
                        } else {
                            "Обычная блокировка видит только адрес сайта, поэтому не может убрать рекламу, которая грузится с того же адреса (например, прероллы и баннеры на сайтах).\n\n" +
                                "Локальный сертификат создаётся прямо на вашем телефоне (без root) и позволяет приложению аккуратно вырезать рекламные куски и пустые рамки внутри страниц. Банковские приложения и мессенджеры при этом не затрагиваются. Удалить сертификат можно в любой момент в настройках телефона."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = {
                        runCatching {
                            val certBytes = store.caDerBytes()
                            val intent = KeyChain.createInstallIntent().apply {
                                putExtra(KeyChain.EXTRA_CERTIFICATE, certBytes)
                                putExtra(KeyChain.EXTRA_NAME, "YPtun AdBlock CA")
                            }
                            installLauncher.launch(intent)
                        }.onFailure { err ->
                            statusNote = "Не удалось открыть установщик: ${err.message}"
                        }
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text(if (isTrusted) "Переустановить сертификат" else "Установить сертификат (CA)")
                }
                FilledTonalButton(
                    onClick = {
                        isTrusted = checkAndroidCaTrusted(store)
                        statusNote = if (isTrusted) {
                            "Сертификат активен."
                        } else {
                            "Сертификат пока не найден в хранилище."
                        }
                    },
                ) {
                    Text("Проверить")
                }
            }
            statusNote?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun checkAndroidCaTrusted(store: AdBlockCaStore): Boolean =
    runCatching {
        val caBytes = store.caDerBytes()
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        tmf.trustManagers
            .filterIsInstance<X509TrustManager>()
            .any { tm -> tm.acceptedIssuers.any { cert: X509Certificate -> cert.encoded.contentEquals(caBytes) } }
    }.getOrDefault(false)
