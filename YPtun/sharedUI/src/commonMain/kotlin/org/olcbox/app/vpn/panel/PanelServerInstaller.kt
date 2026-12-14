package org.olcbox.app.vpn.panel

import androidx.compose.runtime.Composable
import org.olcbox.app.GeneratedAppInfo

data class PanelInstallOptions(
    val host: String,
    val sshPort: Int = 22,
    val sshUser: String = "root",
    val sshPassword: String = "",
    val sshPrivateKey: String = "",
    val panelPort: Int = 8081,
    val exposePublicly: Boolean = false,
    val panelUrl: String = "",
    val adminUser: String = "admin",
    val adminPassword: String = "",
    val clientVersion: String = GeneratedAppInfo.VERSION,
)

data class PanelInstallResult(
    val adminUrl: String,
    val sshTunnelCmd: String,
    val installedRef: String,
)

interface PanelServerInstaller {
    suspend fun install(options: PanelInstallOptions, onLog: (String) -> Unit): Result<PanelInstallResult>
}

@Composable
expect fun rememberPanelServerInstaller(): PanelServerInstaller

private val SAFE_HOST = Regex("^[A-Za-z0-9._-]+$")
private val SAFE_USER = Regex("^[A-Za-z0-9._-]+$")
private val SAFE_URL = Regex("^https?://[A-Za-z0-9._-]+(:[0-9]{1,5})?/?$")
private val SAFE_VERSION = Regex("^[A-Za-z0-9._-]+$")

internal fun buildPanelInstallScript(options: PanelInstallOptions): String {
    val host = options.host.trim()
    require(host.isNotEmpty() && SAFE_HOST.matches(host)) { "Некорректный адрес VPS" }
    val sshUser = options.sshUser.trim().ifEmpty { "root" }
    require(SAFE_USER.matches(sshUser)) { "Некорректный SSH-пользователь" }
    val adminUser = options.adminUser.trim().ifEmpty { "admin" }
    require(SAFE_USER.matches(adminUser)) { "Некорректное имя администратора" }
    val panelPort = options.panelPort
    require(panelPort in 1..65535) { "Некорректный порт панели" }
    val bind = if (options.exposePublicly) "0.0.0.0" else "127.0.0.1"
    val rawUrl = options.panelUrl.trim().trimEnd('/')
    if (rawUrl.isNotEmpty()) {
        require(SAFE_URL.matches(rawUrl)) { "Некорректный URL панели (ожидается http(s)://host[:port])" }
    }
    val ver = options.clientVersion.trim().ifEmpty { GeneratedAppInfo.VERSION }
    require(SAFE_VERSION.matches(ver)) { "Некорректная версия клиента" }
    val tag = if (ver.startsWith("v")) ver else "v$ver"
    val d = "$"
    val urlArg = when {
        rawUrl.isNotEmpty() -> rawUrl
        options.exposePublicly -> if (panelPort == 80) "http://$host" else "http://$host:$panelPort"
        else -> "http://127.0.0.1:$panelPort"
    }
    val passB64 = kotlin.io.encoding.Base64.encode(options.adminPassword.encodeToByteArray())

    return """
        set -euo pipefail
        export DEBIAN_FRONTEND=noninteractive
        if ! command -v git >/dev/null 2>&1; then
          apt-get update -y && apt-get install -y git
        fi
        rm -rf /opt/yptun-panel-src
        ref="$tag"
        if ! git clone --depth 1 --filter=blob:none --sparse --branch "$tag" https://github.com/yanisplugg/yptun.git /opt/yptun-panel-src 2>/dev/null; then
          ref="Beta"
          rm -rf /opt/yptun-panel-src
          git clone --depth 1 --filter=blob:none --sparse --branch Beta https://github.com/yanisplugg/yptun.git /opt/yptun-panel-src
        fi
        git -C /opt/yptun-panel-src sparse-checkout set panel
        if [ ! -f /opt/yptun-panel-src/panel/install.sh ]; then
          echo "Папка panel/ не найдена в ветке ${d}ref" >&2
          exit 1
        fi
        rm -rf /opt/yptun-panel-standalone
        cp -a /opt/yptun-panel-src/panel /opt/yptun-panel-standalone
        if docker container inspect yptun-panel-standalone >/dev/null 2>&1; then
          echo "Обновляю существующий контейнер yptun-panel-standalone…"
          docker rm -f yptun-panel-standalone
        fi
        PANEL_PORT="$panelPort" PANEL_BIND="$bind" bash /opt/yptun-panel-standalone/install.sh "$urlArg"
        pw_b64="$passB64"
        if [ -n "${d}pw_b64" ]; then
          pw=${d}(printf '%s' "${d}pw_b64" | base64 -d)
          docker exec -e YP_ADMIN_USER="$adminUser" -e YP_ADMIN_PASS="${d}pw" yptun-panel-standalone python -c '
import os
from app import core
conn = core.connect("/data/panel.db")
core.create_admin(conn, os.environ["YP_ADMIN_USER"], os.environ["YP_ADMIN_PASS"], role="admin")
print("Admin ready:", os.environ["YP_ADMIN_USER"])
'
        fi
        echo "RESULT::$urlArg/admin/|ssh -L $panelPort:127.0.0.1:$panelPort $sshUser@$host|${d}ref"
    """.trimIndent()
}
