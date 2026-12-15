package org.olcbox.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.olcbox.app.desktop.DesktopPaths
import org.olcbox.app.vpn.adblock.AdBlockCaStore
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate

@Composable
actual fun AdBlockCaInstallSection(modifier: Modifier) {
    val store = remember {
        AdBlockCaStore(DesktopPaths.appDataDir().resolve("adblock_ca").toFile())
    }
    var isTrusted by remember(store) { mutableStateOf(checkDesktopCaTrusted(store)) }
    var statusNote by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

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
                    "Теперь YPtun может вырезать рекламу даже внутри зашифрованных страниц и видео (прероллы, встроенные баннеры и пустые блоки), а не только блокировать рекламные домены. Банки и защищённые сервисы обходятся автоматически."
                } else {
                    "Обычная блокировка видит только адрес сайта, поэтому не может убрать рекламу, которая грузится с того же домена.\n\n" +
                        "Локальный сертификат создаётся прямо на вашем компьютере (без прав администратора) и позволяет аккуратно вырезать рекламные запросы и пустые рамки внутри страниц. Банки и защищённые приложения не затрагиваются, а сертификат можно удалить в любой момент."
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
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { installDesktopCa(store) }
                            isTrusted = checkDesktopCaTrusted(store)
                            statusNote = result
                        }
                    },
                ) {
                    Text(if (isTrusted) "Переустановить сертификат" else "Установить сертификат (CA)")
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        isTrusted = checkDesktopCaTrusted(store)
                        statusNote = if (isTrusted) {
                            "Сертификат активен."
                        } else {
                            "Сертификат не найден в пользовательском хранилище."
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

private fun checkDesktopCaTrusted(store: AdBlockCaStore): Boolean {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return runCatching {
        val caBytes = store.caDerBytes()
        if (os.contains("win")) {
            val ks = KeyStore.getInstance("Windows-ROOT")
            ks.load(null, null)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val cert = ks.getCertificate(aliases.nextElement()) as? X509Certificate ?: continue
                if (cert.encoded.contentEquals(caBytes)) return true
            }
            false
        } else {
            val nssDir = File(System.getProperty("user.home"), ".pki/nssdb")
            if (!nssDir.exists()) return false
            val proc = ProcessBuilder("certutil", "-d", "sql:${nssDir.absolutePath}", "-L", "-n", "YPtun AdBlock Local CA")
                .redirectErrorStream(true)
                .start()
            proc.waitFor() == 0
        }
    }.getOrDefault(false)
}

private fun installDesktopCa(store: AdBlockCaStore): String {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return runCatching {
        store.ensureCa()
        if (os.contains("win")) {
            val cerPath = store.caDerFile().absolutePath
            val proc = ProcessBuilder("certutil", "-user", "-addstore", "Root", cerPath)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val exit = proc.waitFor()
            if (exit == 0) {
                "Сертификат установлен в текущем профиле Windows."
            } else {
                "certutil завершился с кодом $exit: $out"
            }
        } else {
            val pemPath = store.caPemFile().absolutePath
            val nssDir = File(System.getProperty("user.home"), ".pki/nssdb")
            if (nssDir.exists()) {
                val proc = ProcessBuilder(
                    "certutil", "-d", "sql:${nssDir.absolutePath}",
                    "-A", "-t", "C,,", "-n", "YPtun AdBlock Local CA", "-i", pemPath,
                ).redirectErrorStream(true).start()
                if (proc.waitFor() == 0) {
                    return "Сертификат добавлен в NSSDB (~/.pki/nssdb) для браузеров."
                }
            }
            "Файл сертификата сохранён: $pemPath. Импортируйте его в браузер или систему."
        }
    }.getOrElse { "Ошибка установки сертификата: ${it.message}" }
}
