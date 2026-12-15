package org.olcbox.app.vpn.panel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.olcbox.app.vpn.ssh.SshTarget
import org.olcbox.app.vpn.ssh.sshOneShot

internal class SshPanelServerInstaller : PanelServerInstaller {
    override suspend fun install(
        options: PanelInstallOptions,
        onLog: (String) -> Unit,
    ): Result<PanelInstallResult> = withContext(Dispatchers.IO) {
        runCatching {
            val host = options.host.trim()
            require(host.isNotEmpty()) { "Укажите IP или домен VPS" }
            require(options.sshPort in 1..65535) { "Некорректный SSH-порт" }
            val user = options.sshUser.trim().ifEmpty { "root" }
            require(options.sshPassword.isNotEmpty() || options.sshPrivateKey.isNotBlank()) {
                "Укажите пароль или приватный SSH-ключ"
            }
            val target = SshTarget(
                host = host,
                port = options.sshPort,
                login = user,
                password = options.sshPassword,
                privateKey = options.sshPrivateKey,
            )
            onLog("Подключаюсь к VPS и ставлю Панель YPtun (версия клиента ${options.clientVersion})…")
            val output = sshOneShot(target, buildPanelInstallScript(options), onLog)
            output.lineSequence().map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("RESULT::") }
                .forEach(onLog)
            val resultLine = output.lineSequence()
                .map(String::trim)
                .firstOrNull { it.startsWith("RESULT::") }
                ?: error("Установка завершилась, но панель не вернула результат (RESULT::)")
            val parts = resultLine.removePrefix("RESULT::").split('|')
            PanelInstallResult(
                adminUrl = parts.getOrElse(0) { "http://127.0.0.1:8081/admin/" },
                sshTunnelCmd = parts.getOrElse(1) { "ssh -L 8081:127.0.0.1:8081 $user@$host" },
                installedRef = parts.getOrElse(2) { "Beta" },
            )
        }
    }
}
