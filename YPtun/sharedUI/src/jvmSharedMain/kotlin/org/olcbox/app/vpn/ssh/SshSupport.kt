package org.olcbox.app.vpn.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Logger
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Properties
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val SSH_CONNECT_TIMEOUT_MS = 25_000

/**
 * Pins JSch's Ed25519/Ed448 signatures, curve25519 key exchange and chacha20-poly1305 to its Bouncy
 * Castle implementations. JSch otherwise picks them by Java version: Android reports < 15, where the
 * defaults need BC — which the app did not ship — so they all came up "not available", an Ed25519 key
 * was never offered and every key login failed with "Auth fail". The desktop used the JDK's own,
 * which a trimmed runtime may lack too. One implementation, identical everywhere.
 */
internal val useBouncyCastleAlgorithms: Unit by lazy {
    JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
    JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
    JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
    JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
    JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
    JSch.setConfig("chacha20-poly1305@openssh.com", "com.jcraft.jsch.bc.ChaCha20Poly1305")
}

/**
 * Opens an authenticated SSH [Session] with password auth, mirroring what OpenSSH/paramiko do so a
 * password that logs in fine from a terminal also logs in here. This is shared by the WDTT and MasterDNS
 * VPS auto-installers (which were each carrying their own slightly-different copy).
 *
 * What makes it robust:
 *  - The password is sanitised: surrounding whitespace and CR/LF are stripped. A password field shows
 *    only dots, so a value pasted from a manager (or with a stray trailing newline/space) looks
 *    identical to the correct one — this is the usual reason "the exact same password" works in a
 *    terminal but fails in the app. If sanitising changes the length we say so in the log.
 *  - BOTH interactive methods the server may offer are attempted — plain "password" AND
 *    keyboard-interactive (password-over-PAM) — with the same password answering each. publickey is
 *    left out (we have no key) but the host key is accepted automatically.
 *  - JSch's own protocol negotiation is streamed into [onLog], so when auth still fails the real
 *    cause (which methods the server offered, where it broke) is visible instead of a bare code.
 *
 * On an authentication failure it throws a [RuntimeException] with an actionable, localized hint.
 */
internal fun openSshSession(
    host: String,
    port: Int,
    login: String,
    rawPassword: String,
    onLog: (String) -> Unit,
    logProgress: Boolean = true,
    // When non-blank, authenticate with this PEM/OpenSSH private key (publickey) instead of a password;
    // [privateKeyPassphrase] unlocks an encrypted key. Password auth is used only when this is blank.
    privateKey: String = "",
    privateKeyPassphrase: String = "",
): Session {
    val user = login.ifBlank { "root" }
    val useKey = privateKey.isNotBlank()
    val password = rawPassword.trim()
    if (logProgress && !useKey && password.length != rawPassword.length) {
        onLog(
            "⚠ Пароль содержал пробелы/перевод строки по краям — убрал их " +
                "(было ${rawPassword.length}, стало ${password.length} симв.). " +
                "Если пароль реально оканчивается пробелом — напиши, отключу очистку."
        )
    }

    // Stream JSch's negotiation log into the on-screen log so auth problems are diagnosable. INFO and
    // above keeps it readable. Silenced for the many repeated upload connections (logProgress=false)
    // so the log isn't drowned in per-connection "ssh:" chatter.
    JSch.setLogger(object : Logger {
        override fun isEnabled(level: Int): Boolean = logProgress && level >= Logger.INFO
        override fun log(level: Int, message: String) {
            if (logProgress) onLog("ssh: $message")
        }
    })

    useBouncyCastleAlgorithms
    val jsch = JSch()
    if (useKey) {
        // Load the key into JSch. mwiede's fork parses PEM (RSA/EC/…) and the newer OpenSSH format.
        // A bad/locked key surfaces below as an actionable message rather than a bare stack trace.
        val passBytes = privateKeyPassphrase.takeIf { it.isNotEmpty() }?.toByteArray()
        try {
            jsch.addIdentity("olcbox-key", privateKey.trim().toByteArray(), null, passBytes)
        } catch (e: Exception) {
            throw RuntimeException(
                "Не удалось прочитать SSH-ключ: ${e.message}. Убедись, что вставлен ПРИВАТНЫЙ ключ " +
                    "целиком (строки BEGIN/END включительно). Если ключ с паролем — заполни поле «Пароль ключа»."
            )
        }
    }
    val session = jsch.getSession(user, host, port)
    if (!useKey) session.setPassword(password)
    session.setConfig(Properties().apply {
        // VPSes rarely have a known host key on first contact; accept it (the auth still protects
        // the channel).
        put("StrictHostKeyChecking", "no")
        // Key mode offers only publickey; password mode tries the plain "password" method and
        // keyboard-interactive (some servers gate password auth through PAM/keyboard-interactive only).
        put("PreferredAuthentications", if (useKey) "publickey" else "password,keyboard-interactive")
    })
    session.userInfo = if (useKey) SshKeyUserInfo(privateKeyPassphrase) else SshPasswordUserInfo(password)

    if (logProgress) {
        val how = if (useKey) "ключ" else "пароль ${password.length} симв."
        onLog("Подключение к $host:$port (пользователь '$user', $how)…")
    }
    try {
        session.connect(SSH_CONNECT_TIMEOUT_MS)
    } catch (e: Exception) {
        val msg = e.message.orEmpty()
        if (msg.contains("Auth fail", ignoreCase = true) || msg.contains("Auth cancel", ignoreCase = true)) {
            // JSch names the methods the server actually offered (e.g. "...for methods
            // 'publickey,password'") — surface that verbatim plus the real causes.
            throw if (useKey) {
                RuntimeException(
                    "Не удалось войти под '$user' по ключу ($msg). Проверь: " +
                        "1) публичная часть ключа добавлена в ~/.ssh/authorized_keys на VPS для '$user'; " +
                        "2) вставлен ПРИВАТНЫЙ ключ целиком; 3) для ключа с паролем заполнено поле «Пароль ключа»; " +
                        "4) на VPS PubkeyAuthentication yes. Детали — в логе выше (строки 'ssh:')."
                )
            } else {
                RuntimeException(
                    "Не удалось войти под '$user' ($msg). Проверь по порядку: " +
                        "1) в пароле нет лишних пробелов/символов (поле скрывает их за точками); " +
                        "2) на VPS в /etc/ssh/sshd_config заданы PermitRootLogin yes, " +
                        "PasswordAuthentication yes и KbdInteractiveAuthentication yes, затем " +
                        "systemctl restart ssh. Подробности SSH-согласования — в логе выше (строки 'ssh:')."
                )
            }
        }
        throw e
    }
    return session
}

/**
 * Runs [command] on a fresh exec channel, merges stdout+stderr and returns the combined text. Throws
 * if the remote command exits non-zero (with the output as the message). Use this for everything —
 * including a whole multi-line install script as the command — so nothing relies on a separate
 * uploaded file or an SFTP subsystem.
 */
internal fun sshExec(session: Session, command: String): String {
    val channel = session.openChannel("exec") as ChannelExec
    val merged = ByteArrayOutputStream()
    channel.setCommand(command)
    channel.setErrStream(merged) // fold stderr into the same buffer
    val out = channel.inputStream
    channel.connect(SSH_CONNECT_TIMEOUT_MS)
    try {
        val buf = ByteArray(8192)
        while (true) {
            while (out.available() > 0) {
                val n = out.read(buf)
                if (n < 0) break
                merged.write(buf, 0, n)
            }
            if (channel.isClosed) {
                if (out.available() > 0) continue
                break
            }
            Thread.sleep(50)
        }
    } finally {
        channel.disconnect()
    }
    val text = merged.toString(Charsets.UTF_8.name())
    val code = channel.exitStatus
    if (code != 0) {
        throw RuntimeException("Команда завершилась с кодом $code:\n${text.trim()}")
    }
    return text
}

/**
 * Connection parameters reused for every one-shot step of an install.
 */
internal data class SshTarget(
    val host: String,
    val port: Int,
    val login: String,
    val password: String,
    /** PEM/OpenSSH private key for publickey auth; when non-blank it takes precedence over [password]. */
    val privateKey: String = "",
    /** Passphrase unlocking an encrypted [privateKey]; empty for an unencrypted key. */
    val passphrase: String = "",
)

/**
 * Opens a FRESH connection, runs ONE small exec [command] (no stdin), returns its output, closes.
 *
 * This is the ONLY remote primitive we use, because it is the only one observed to work on the user's
 * VPS: a single small command on a fresh connection (the `uname -m` probe). That server resets the
 * link the moment a SECOND channel is opened on the same connection, so reusing a session for multiple
 * commands — or streaming a binary through one channel's stdin — always died. Slower (a login per
 * step) but reliable. [logProgress] is true only for the first call so auth diagnostics show once.
 */
internal fun sshOneShot(
    target: SshTarget,
    command: String,
    onLog: (String) -> Unit,
    logProgress: Boolean = false,
): String {
    val session = openSshSession(
        target.host, target.port, target.login, target.password, onLog, logProgress,
        privateKey = target.privateKey, privateKeyPassphrase = target.passphrase,
    )
    try {
        return sshExec(session, command)
    } finally {
        session.disconnect()
    }
}

/**
 * Lands [data] at [remotePath]: **one SFTP transfer first**, chunked base64 only if that fails.
 *
 * The chunked path costs one full SSH login per 100 KB — a 20 MB core is ~270 logins and minutes of
 * wall time. It exists because ONE server (the owner's VPS) resets the link on a second channel, so
 * it was made the only path for everyone. SFTP on a fresh connection is what every normal server
 * does in a single transfer, so it is tried first and the slow path stays as the safety net.
 *
 * Either way the landed file is verified against [data] before this returns — a truncated upload
 * used to reach `gunzip` as a corrupt binary with no hint of why.
 */
internal fun sshUpload(
    target: SshTarget,
    data: ByteArray,
    remotePath: String,
    onLog: (String) -> Unit,
) {
    val viaSftp = runCatching {
        sshUploadViaSftp(target, data, remotePath, onLog)
        sshVerifyUpload(target, data, remotePath, onLog)
    }
    if (viaSftp.isSuccess) return
    onLog("…одним файлом не вышло (${viaSftp.exceptionOrNull()?.message?.take(200)}), грузим частями")
    sshUploadInChunks(target, data, remotePath, onLog)
    sshVerifyUpload(target, data, remotePath, onLog)
}

/** One fresh connection, one SFTP channel, the whole file in one `put`. */
private fun sshUploadViaSftp(
    target: SshTarget,
    data: ByteArray,
    remotePath: String,
    onLog: (String) -> Unit,
) {
    onLog("…заливаю ${data.size / 1024} КБ одним файлом (SFTP)")
    val session = openSshSession(
        target.host, target.port, target.login, target.password, onLog, logProgress = false,
        privateKey = target.privateKey, privateKeyPassphrase = target.passphrase,
    )
    try {
        val channel = session.openChannel("sftp") as ChannelSftp
        channel.connect(SSH_CONNECT_TIMEOUT_MS)
        try {
            ByteArrayInputStream(data).use { channel.put(it, remotePath, ChannelSftp.OVERWRITE) }
        } finally {
            channel.disconnect()
        }
    } finally {
        session.disconnect()
    }
}

/**
 * Confirms the remote file is byte-for-byte what we sent. sha256sum when the server has it (every
 * mainstream image does), otherwise the byte count — which still catches the realistic failure, a
 * transfer that stopped early.
 */
private fun sshVerifyUpload(
    target: SshTarget,
    data: ByteArray,
    remotePath: String,
    onLog: (String) -> Unit,
) {
    val q = remotePath.shellSingleQuote()
    val probe = sshOneShot(
        target,
        "if command -v sha256sum >/dev/null 2>&1; then sha256sum < $q | cut -d' ' -f1; " +
            "else printf 'size:'; wc -c < $q; fi",
        onLog,
    ).trim()
    val expected = if (probe.startsWith("size:")) {
        "size:${data.size}"
    } else {
        java.security.MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }
    }
    val actual = probe.replace(" ", "")
    if (!actual.equals(expected, ignoreCase = true)) {
        throw RuntimeException("Загруженный файл не совпал с исходным (ожидали $expected, получили $actual)")
    }
}

/**
 * Fallback path: truncate the file, then append the base64-decoded bytes in chunks — each chunk a
 * separate small `printf '…' | base64 -d >> file` command on its OWN fresh connection. base64 is
 * split on 4-char boundaries so the per-chunk decodes concatenate to the exact original. Reports
 * progress through [onLog].
 */
private fun sshUploadInChunks(
    target: SshTarget,
    data: ByteArray,
    remotePath: String,
    onLog: (String) -> Unit,
) {
    val q = remotePath.shellSingleQuote()
    sshOneShot(target, ": > $q", onLog) // truncate/create
    // java.util.Base64 (JDK8+) instead of android.util.Base64: same NO_WRAP output, and this file is
    // shared with the desktop.
    val b64 = java.util.Base64.getEncoder().encodeToString(data)
    // The whole command is one argv element to the server's `sh -c`, and Linux caps a single argument
    // at MAX_ARG_STRLEN = 128 KB (131072). Keep the chunk comfortably under that (the command also
    // carries the `printf '%s' '…' | base64 -d >> …` wrapper). Multiple of 4 so each chunk decodes
    // cleanly and the per-chunk decodes concatenate to the exact original.
    val chunk = 100_000
    val total = (b64.length + chunk - 1) / chunk
    var index = 0
    var sent = 0
    while (index < b64.length) {
        val end = minOf(index + chunk, b64.length)
        val part = b64.substring(index, end)
        sshOneShot(target, "printf '%s' '$part' | base64 -d >> $q", onLog)
        index = end
        sent++
        onLog("…загружено $sent/$total (${(end.toLong() * 100 / b64.length)}%)")
    }
}

/**
 * Where the bundled server binaries come from: Android reads them out of assets, the desktop out of
 * the classpath. Returns null when the platform has no such file.
 */
fun interface ServerBinarySource {
    fun bytesOrNull(path: String): ByteArray?
}

/**
 * Loads a bundled gzip'd server binary as GZIP bytes ready to upload. The build ships it as
 * "<basePath>.gz", but Android's asset packaging DECOMPRESSES .gz assets and stores the raw file
 * under "<basePath>" (no extension) — so opening "<basePath>.gz" at runtime throws FileNotFound. We
 * therefore try the plain name first, then ".gz". If what we read is the raw (decompressed) binary we
 * re-gzip it in-app so the upload stays small and the server-side `gunzip` still works; if it's
 * already gzip we pass it through. Throws if neither file exists.
 */
internal fun loadServerBinaryGz(binaries: ServerBinarySource, basePath: String): ByteArray {
    val raw = binaries.bytesOrNull(basePath)
        ?: binaries.bytesOrNull("$basePath.gz")
        ?: error("В сборке нет бинарника сервера ($basePath[.gz])")
    return gzipIfNeeded(raw)
}

/** Passes gzip bytes through, gzips anything else. */
internal fun gzipIfNeeded(raw: ByteArray): ByteArray {
    val isGzip = raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
    if (isGzip) return raw
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(raw) }
    return out.toByteArray()
}

/** Wraps [this] in single quotes for safe shell interpolation, escaping any embedded single quote. */
internal fun String.shellSingleQuote(): String = "'" + replace("'", "'\\''") + "'"

/**
 * JSch auth helper: supplies [password] for BOTH the "password" method and the keyboard-interactive
 * prompt, and auto-accepts the unknown host key. Without the keyboard-interactive answer, servers that
 * gate password auth through PAM/keyboard-interactive fail with "Auth fail" even for a correct password.
 */
/**
 * JSch auth helper for publickey auth: supplies the key [passphrase] (JSch calls getPassphrase for an
 * encrypted key) and auto-accepts the unknown host key. No password prompts are answered.
 */
private class SshKeyUserInfo(private val passphrase: String) : UserInfo {
    override fun getPassphrase(): String? = passphrase.takeIf { it.isNotEmpty() }
    override fun getPassword(): String? = null
    override fun promptPassword(message: String?): Boolean = false
    override fun promptPassphrase(message: String?): Boolean = passphrase.isNotEmpty()
    override fun promptYesNo(message: String?): Boolean = true // accept host key
    override fun showMessage(message: String?) {}
}

private class SshPasswordUserInfo(private val password: String) : UserInfo, UIKeyboardInteractive {
    // The "password" method is offered once (JSch also uses Session.setPassword for the first attempt).
    private var passwordOffered = false
    // Count of ANSWERED keyboard-interactive prompt rounds. Many VPSes accept the password ONLY via
    // keyboard-interactive (password-over-PAM; the plain "password" method isn't offered), and some PAM
    // stacks span SEVERAL rounds even for a correct password. Answering every round (bounded below the
    // default MaxAuthTries so a WRONG password still fails cleanly) covers those.
    private var kbdRounds = 0

    override fun getPassphrase(): String? = null
    override fun getPassword(): String = password
    override fun promptPassword(message: String?): Boolean {
        if (passwordOffered) return false
        passwordOffered = true
        return true
    }

    override fun promptPassphrase(message: String?): Boolean = false
    override fun promptYesNo(message: String?): Boolean = true // accept host key / generic confirms
    override fun showMessage(message: String?) {}
    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?
    ): Array<String>? {
        // Info/banner rounds carry no prompts — acknowledge without consuming a round.
        if (prompt.isNullOrEmpty()) return emptyArray()
        if (kbdRounds >= MAX_KBD_ROUNDS) return null
        kbdRounds++
        // Answer every prompt with the password (OpenSSH/paramiko behaviour for password-over-PAM).
        return Array(prompt.size) { password }
    }

    private companion object {
        const val MAX_KBD_ROUNDS = 4
    }
}

/**
 * Restarts one or more systemd units (supports unit names or shell globs under /etc/systemd/system/)
 * over SSH without touching binaries, configs or keys.
 */
internal suspend fun sshRestartSystemd(
    target: SshTarget,
    unitPatterns: List<String>,
    label: String,
    onLog: (String) -> Unit
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        require(target.host.isNotBlank()) { "Не указан IP/хост VPS" }
        require(target.privateKey.isNotBlank() || target.password.isNotBlank()) {
            "Укажи пароль SSH или SSH-ключ"
        }
        onLog("Перезагружаю $label на ${target.host}…")
        val patternsJoined = unitPatterns.joinToString(" ") { it.shellSingleQuote() }
        val script = """
            set -e
            FOUND=0
            for pat in $patternsJoined; do
              for f in /etc/systemd/system/${'$'}pat /etc/systemd/system/${'$'}pat.service; do
                [ -e "${'$'}f" ] || continue
                u=${'$'}(basename "${'$'}f" .service)
                systemctl restart "${'$'}u"
                systemctl is-active --quiet "${'$'}u" || {
                  echo "ОШИБКА: служба ${'$'}u не запустилась"
                  journalctl -u "${'$'}u" -n 10 --no-pager 2>/dev/null || true
                  exit 1
                }
                echo "Служба ${'$'}u перезагружена и активна"
                FOUND=1
              done
            done
            if [ "${'$'}FOUND" = "0" ]; then
              echo "ОШИБКА: служба $label на сервере не найдена"
              exit 1
            fi
            echo "RESTARTED::OK"
        """.trimIndent()
        val output = sshOneShot(target, script, onLog)
        output.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && it != "RESTARTED::OK" }
            .forEach(onLog)
        require(output.contains("RESTARTED::OK")) {
            "Сервер не подтвердил перезапуск $label — см. лог выше"
        }
        "$label перезагружен"
    }
}

/**
 * Removes systemd units, binaries and config directories for single-instance backends over SSH.
 */
internal suspend fun sshUninstallSystemd(
    target: SshTarget,
    units: List<String>,
    removePaths: List<String>,
    label: String,
    extraCleanup: String = "",
    onLog: (String) -> Unit
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        require(target.host.isNotBlank()) { "Не указан IP/хост VPS" }
        require(target.privateKey.isNotBlank() || target.password.isNotBlank()) {
            "Укажи пароль SSH или SSH-ключ"
        }
        onLog("Удаляю $label с ${target.host}…")
        val unitsJoined = units.joinToString(" ") { it.shellSingleQuote() }
        val pathsJoined = removePaths.joinToString(" ") { it.shellSingleQuote() }
        val script = """
            set -e
            for u in $unitsJoined; do
              systemctl disable --now "${'$'}u" >/dev/null 2>&1 || true
              rm -f "/etc/systemd/system/${'$'}u.service"
            done
            systemctl daemon-reload >/dev/null 2>&1 || true
            rm -rf $pathsJoined
            $extraCleanup
            echo "REMOVED::OK"
        """.trimIndent()
        val output = sshOneShot(target, script, onLog)
        output.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && it != "REMOVED::OK" }
            .forEach(onLog)
        require(output.contains("REMOVED::OK")) {
            "Сервер не подтвердил удаление $label — см. лог выше"
        }
        "$label удалён с VPS"
    }
}
