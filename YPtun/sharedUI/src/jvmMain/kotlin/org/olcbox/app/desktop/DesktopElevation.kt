package org.olcbox.app.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Windows elevation, asked for **at launch** instead of on the first connect.
 *
 * TUN mode needs administrator rights (wintun + the routing table), and the process cannot gain them
 * while it runs — it has to relaunch itself through UAC. Doing that lazily, from the connect path,
 * meant the app visibly closed and reopened the moment the user pressed Connect for the first time.
 * On the portable build that is at its worst: the window vanishes mid-click and the tunnel only
 * comes up on the second attempt ("перед 1 коннектом портейбл версия перезапускается").
 *
 * Asking before the first window is shown turns the whole thing into a single UAC prompt at launch.
 * The lazy path in WindowsTunController stays as the safety net for someone who dismisses the prompt
 * (or later switches to TUN mode from proxy mode).
 *
 * Nothing is asked in proxy mode: that path never touches wintun, so those users see no UAC at all.
 */
object DesktopElevation {

    /** Optional clean shutdown hook set by desktop main() so any caller triggering UAC closes cleanly. */
    @Volatile
    var onRelaunchExit: (() -> Unit)? = null

    /**
     * Marks a process we started ourselves. Distinct from
     * `WindowsTunController.ELEVATED_START_ARGUMENT`, which additionally means "connect once you are
     * up" — a startup elevation must NOT auto-connect. Its only job is to stop a relaunch loop when
     * elevation somehow does not take.
     */
    const val STARTUP_ELEVATION_ARGUMENT = "--olcbox-elevated-at-startup"

    /**
     * Same as [STARTUP_ELEVATION_ARGUMENT] plus auto-connects the active location right after the
     * elevated window opens (used when elevating because the user clicked Connect or TUN/Zapret).
     */
    const val ELEVATED_AUTO_CONNECT_ARGUMENT = "--olcbox-start-vpn-after-elevation"

    private val isWindows: Boolean =
        System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")

    /** Elevation state of this process (`shell32!IsUserAnAdmin`); a process cannot change it. */
    fun isElevated(): Boolean =
        runCatching { Shell32Elevation.INSTANCE.IsUserAnAdmin() }.getOrDefault(false)

    /**
     * True when switching to TUN mode would have to come back through UAC — i.e. the UI should ask
     * the user before restarting the app. False on non-Windows and when we already have rights.
     */
    fun needsAdministratorForTun(): Boolean = isWindows && !isElevated()

    /**
     * True when activating Zapret on Windows should request Administrator rights (needed for the
     * WinDivert kernel driver / system-wide DPI bypass and TUN mode).
     */
    fun needsAdministratorForZapret(): Boolean = isWindows && !isElevated() && canRelaunchExecutable()

    private fun canRelaunchExecutable(): Boolean {
        val command = ProcessHandle.current().info().command().orElse(null) ?: return false
        val lower = command.lowercase(Locale.ROOT)
        return lower.endsWith(".exe") && !lower.endsWith("java.exe") && !lower.endsWith("javaw.exe")
    }

    /**
     * Relaunches this process elevated when TUN mode will need it. Returns true when a relaunch was
     * started, in which case the caller must exit **without** showing a window — the elevated copy is
     * the one that continues.
     *
     * False (carry on as we are) whenever: not Windows, already elevated, this IS the relaunched
     * copy, the saved connection mode is proxy, or UAC was dismissed.
     */
    fun relaunchElevatedForStartup(args: Array<String>): Boolean {
        if (!isWindows) return false
        if (STARTUP_ELEVATION_ARGUMENT in args || ELEVATED_AUTO_CONNECT_ARGUMENT in args) return false
        if (isElevated()) return false
        if (!savedModeNeedsAdmin()) return false
        return relaunchElevated(args.toList(), autoConnect = false)
    }

    fun isPackagedWindows(): Boolean = isWindows && canRelaunchExecutable()

    /**
     * Relaunches elevated on demand — the user just switched to TUN mode or activated Zapret in a
     * process without administrator rights (e.g. portable build). Returns true when the elevated
     * copy is starting and this one should exit.
     */
    fun relaunchElevatedNow(autoConnect: Boolean = false): Boolean {
        if (!isWindows) return false
        if (isElevated()) return false
        PortableData.flushNow()
        val current = ProcessHandle.current().info().arguments().orElse(emptyArray()).toList()
        return relaunchElevated(current, autoConnect = autoConnect)
    }

    private fun relaunchElevated(currentArguments: List<String>, autoConnect: Boolean): Boolean {
        val info = ProcessHandle.current().info()
        val command = info.command().orElse(null) ?: return false
        // Only a real launcher can be relaunched. Running from a JDK (gradle :run, an IDE) would
        // otherwise re-exec java.exe without its classpath and start nothing at all.
        if (!canRelaunchExecutable()) {
            return false
        }
        val filtered = currentArguments.filterNot {
            it == STARTUP_ELEVATION_ARGUMENT || it == ELEVATED_AUTO_CONNECT_ARGUMENT
        }
        val arguments = filtered + if (autoConnect) ELEVATED_AUTO_CONNECT_ARGUMENT else STARTUP_ELEVATION_ARGUMENT
        val workingDir = System.getProperty("user.dir").orEmpty()
        val argLine = arguments.joinToString(separator = " ") { it.windowsCommandLineArgument() }
        val directResult = runCatching {
            val hInst = Shell32Elevation.INSTANCE.ShellExecuteW(
                null,
                WString("runas"),
                WString(command),
                WString(argLine),
                workingDir.takeIf { it.isNotBlank() }?.let(::WString),
                1 /* SW_SHOWNORMAL */
            )
            val code = hInst?.let { Pointer.nativeValue(it) } ?: 0L
            code > 32L
        }
        if (directResult.isSuccess) {
            return directResult.getOrDefault(false)
        }
        return runCatching {
            val script = restartAsAdministratorScript(
                command = command,
                arguments = arguments,
                workingDirectory = workingDir,
            )
            runPowerShell(script)
        }.getOrDefault(false)
    }

    /**
     * True when startup must request UAC: either the user enabled "Always run as administrator"
     * in Settings (applies to both installed and portable builds), or an installed build's saved
     * connection mode is TUN.
     */
    private fun savedModeNeedsAdmin(): Boolean {
        val behaviorText = if (DesktopRuntimeMode.isPortable) {
            PortableData.peekSettingText("settings/app_behavior.json")
                ?: standardSettingsFile("app_behavior.json")?.let { runCatching { it.readText() }.getOrNull() }
        } else {
            runCatching { DesktopPaths.appDataDir().resolve("settings").resolve("app_behavior.json").toFile().readText() }.getOrNull()
        }
        val alwaysAdmin = behaviorText?.let { raw ->
            runCatching {
                Json.parseToJsonElement(raw).jsonObject["alwaysRunAsAdmin"]?.jsonPrimitive?.booleanOrNull
            }.getOrNull()
        } == true
        if (alwaysAdmin) return true

        // Without explicit "always run as admin", the portable build stays non-elevated at launch
        // so double-clicking it never raises UAC until the user chooses TUN/Zapret Root.
        if (DesktopRuntimeMode.isPortable) return false
        val file = DesktopPaths.appDataDir().resolve("settings").resolve("ui.json")
        val mode = runCatching {
            Json.parseToJsonElement(file.toFile().readText())
                .jsonObject["connectionMode"]?.jsonPrimitive?.content
        }.getOrNull()?.trim()
        if (mode.isNullOrBlank()) return true
        return !"proxy".equals(mode, ignoreCase = true)
    }

    private fun standardSettingsFile(name: String): java.io.File? {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
        val base = appData?.let { java.io.File(it) } ?: java.io.File(System.getProperty("user.home"), "AppData\\Roaming")
        val f = java.io.File(base, "YPtun\\settings\\$name")
        return f.takeIf { it.isFile }
    }

    /** Returns true only if UAC was accepted and the elevated process actually started. */
    private fun runPowerShell(script: String): Boolean {
        val process = ProcessBuilder(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
            "-Command", script
        ).redirectErrorStream(true).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return false
        }
        return process.exitValue() == 0
    }

    /**
     * Same shape as WindowsTunController's own relaunch script — `Start-Process -Verb RunAs` is what
     * raises the UAC prompt, and it exits non-zero when the prompt is dismissed.
     */
    private fun restartAsAdministratorScript(
        command: String,
        arguments: List<String>,
        workingDirectory: String,
    ): String {
        val quotedArguments = arguments
            .joinToString(separator = " ") { it.windowsCommandLineArgument() }
            .powershellLiteral()
        val workingDirectoryLine = workingDirectory
            .takeIf { it.isNotBlank() }
            ?.let { "  WorkingDirectory = ${it.powershellLiteral()}" }
            .orEmpty()
        return """
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}startArgs = @{
              FilePath = ${command.powershellLiteral()}
              Verb = 'RunAs'
              ArgumentList = $quotedArguments
            $workingDirectoryLine
            }
            Start-Process @startArgs | Out-Null
        """.trimIndent()
    }

    private fun String.powershellLiteral(): String = "'${replace("'", "''")}'"

    private fun String.windowsCommandLineArgument(): String {
        if (isEmpty()) return "\"\""
        if (none { it.isWhitespace() || it == '"' }) return this
        val quoted = StringBuilder("\"")
        var pendingBackslashes = 0
        for (char in this) {
            when (char) {
                '\\' -> pendingBackslashes++
                '"' -> {
                    repeat(pendingBackslashes * 2 + 1) { quoted.append('\\') }
                    quoted.append(char)
                    pendingBackslashes = 0
                }
                else -> {
                    repeat(pendingBackslashes) { quoted.append('\\') }
                    pendingBackslashes = 0
                    quoted.append(char)
                }
            }
        }
        repeat(pendingBackslashes * 2) { quoted.append('\\') }
        return quoted.append('"').toString()
    }
}

private interface Shell32Elevation : StdCallLibrary {
    fun IsUserAnAdmin(): Boolean
    fun ShellExecuteW(
        hwnd: Pointer?,
        lpOperation: WString?,
        lpFile: WString,
        lpParameters: WString?,
        lpDirectory: WString?,
        nShowCmd: Int,
    ): Pointer?

    companion object {
        val INSTANCE: Shell32Elevation by lazy { Native.load("shell32", Shell32Elevation::class.java) }
    }
}
