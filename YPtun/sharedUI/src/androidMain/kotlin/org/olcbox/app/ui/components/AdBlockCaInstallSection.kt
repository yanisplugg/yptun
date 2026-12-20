package org.olcbox.app.ui.components

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.security.KeyChain
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
        if (isTrusted) {
            statusNote = "Сертификат установлен и активен."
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

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val savedLabel = exportCaToDownloads(context, store)
                            statusNote = if (savedLabel != null) {
                                "Файл сохранён в Загрузки ($savedLabel).\n" +
                                    "В настройках откройте: Шифрование и учётные данные → Установить сертификат → Сертификат ЦС → «Всё равно установить» → выберите $savedLabel."
                            } else {
                                "Не удалось сохранить файл в Загрузки. Попробуйте ещё раз."
                            }
                            runCatching {
                                val secIntent = Intent(Settings.ACTION_SECURITY_SETTINGS)
                                installLauncher.launch(secIntent)
                            }.onFailure {
                                runCatching {
                                    installLauncher.launch(Intent(Settings.ACTION_SETTINGS))
                                }
                            }
                        } else {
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
                        }
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text(
                        if (isTrusted) {
                            "Переустановить сертификат"
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            "Сохранить сертификат и открыть Настройки"
                        } else {
                            "Установить сертификат (CA)"
                        },
                    )
                }

                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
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

private fun exportCaToDownloads(context: Context, store: AdBlockCaStore): String? =
    runCatching {
        store.ensureCa()
        val pemBytes = store.caPemFile().readBytes()
        val fileName = "yptun-adblock-ca.crt"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            // Remove any previous copy with the same name so Android doesn't create (1), (2)...
            runCatching {
                resolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(fileName),
                )
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { it.write(pemBytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            fileName
        } else {
            @Suppress("DEPRECATION")
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            downloads.mkdirs()
            File(downloads, fileName).writeBytes(pemBytes)
            fileName
        }
    }.getOrNull()

private fun checkAndroidCaTrusted(store: AdBlockCaStore): Boolean =
    runCatching {
        val caCert = store.ensureCa().certificate
        val caBytes = caCert.encoded

        // Primary: query AndroidCAStore directly so user-installed CAs ("user:*") are always
        // visible even when the app's own NetworkSecurityConfig defaults to system CAs only.
        val foundInCaStore = runCatching {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            val aliases = ks.aliases()
            var matched = false
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
                if (cert.encoded.contentEquals(caBytes) ||
                    (cert.serialNumber == caCert.serialNumber &&
                        cert.subjectX500Principal == caCert.subjectX500Principal)
                ) {
                    matched = true
                    break
                }
            }
            matched
        }.getOrDefault(false)
        if (foundInCaStore) return@runCatching true

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        tmf.trustManagers
            .filterIsInstance<X509TrustManager>()
            .any { tm -> tm.acceptedIssuers.any { cert: X509Certificate -> cert.encoded.contentEquals(caBytes) } }
    }.getOrDefault(false)
