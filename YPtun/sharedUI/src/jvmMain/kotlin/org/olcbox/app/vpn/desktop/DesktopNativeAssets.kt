package org.olcbox.app.vpn.desktop

import org.olcbox.app.desktop.DesktopOs
import org.olcbox.app.desktop.DesktopPaths
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.Path
import kotlin.io.path.exists

internal object DesktopNativeAssets {
    fun resolveOlcRtcBinary(): Path {
        return resolveOlcRtcBinaryCandidates().first()
    }

    fun resolveOlcRtcBinaryCandidates(): List<Path> {
        val fileNames = olcRtcFileNames()
        return fileNames.mapNotNull { resolveOlcRtcBinaryOrNull(it) }.also {
            if (it.isEmpty()) {
                error("Bundled native binary is missing: ${fileNames.joinToString(", ") { name -> "native/$name" }}")
            }
        }
    }

    private fun resolveOlcRtcBinaryOrNull(fileName: String): Path? {
        return try {
            resolveBinary(
                fileName = fileName,
                resourceName = "native/$fileName",
                candidates = olcRtcSourceCandidates(fileName)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun olcRtcFileNames(): List<String> {
        return when (DesktopPaths.os) {
            DesktopOs.MacOS -> listOf(
                "olcrtc-darwin-${desktopArch()}",
                "olcrtc-darwin-${desktopArchFallback()}"
            ).distinct()
            // arm64 first, amd64 as the fallback: an arm64 build carries the native binary, but an
            // x64 build running under Windows-on-ARM emulation must still find its amd64 one.
            DesktopOs.Windows -> listOf(
                "olcrtc-windows-${desktopArch()}.exe",
                "olcrtc-windows-${desktopArchFallback()}.exe"
            ).distinct()
            DesktopOs.Linux -> listOf("olcrtc-linux-${desktopArch()}")
            DesktopOs.Other -> error("Olcbox desktop supports macOS, Windows and Linux")
        }
    }

    private fun olcRtcFileName(): String = olcRtcFileNames().first()

    private fun desktopArchFallback(): String {
        return when (desktopArch()) {
            "arm64" -> "amd64"
            "amd64" -> "arm64"
            else -> "amd64"
        }
    }

    fun resolveOlcRtcDataDir(): Path {
        val target = DesktopPaths.appDataDir().resolve("olcrtc-data")
        Files.createDirectories(target)
        copyDataFile("names", target)
        copyDataFile("surnames", target)
        return target
    }

    fun resolveHevSocks5TunnelBinary(): Path {
        val fileName = hevSocks5TunnelFileName()
        return resolveBinary(
            fileName = fileName,
            resourceName = "native/$fileName",
            candidates = hevSocks5TunnelSourceCandidates(fileName)
        )
    }

    fun resolveWindowsTun2SocksBinary(): Path {
        val fileName = windowsTun2SocksFileName()
        val binary = resolveBinary(
            fileName = fileName,
            resourceName = "native/$fileName",
            candidates = windowsTun2SocksSourceCandidates(fileName)
        )
        copyRuntimeAsset("wintun.dll")
        return binary
    }

    /**
     * Unpacks wintun.dll next to the other binaries so sing-box's in-core TUN on Windows can load it.
     */
    fun ensureWintun(): Path? {
        if (DesktopPaths.os != DesktopOs.Windows) return null
        return runCatching { copyRuntimeAsset("wintun.dll") }.getOrNull()
    }

    /**
     * Unpacks cronet (NaïveProxy's HTTP/2+QUIC engine) next to the other natives and returns the
     * directory, which the core adds to its PATH so the `with_purego` loader can find it by name.
     *
     * Best-effort: a build without the library simply has no NaïveProxy support, and every other
     * protocol is unaffected — so a missing resource returns the directory rather than throwing.
     */
    fun resolveCronetLibraryDir(): Path {
        val target = DesktopPaths.appDataDir().resolve("bin")
        Files.createDirectories(target)
        runCatching { copyRuntimeAsset(cronetFileName()) }
        return target
    }

    private fun cronetFileName(): String = when (DesktopPaths.os) {
        DesktopOs.Windows -> "libcronet.dll"
        DesktopOs.Linux -> "libcronet.so"
        DesktopOs.MacOS -> "libcronet.dylib"
        DesktopOs.Other -> "libcronet.so"
    }

    /** AdGuard Trust Tunnel CLI, run in SOCKS-only mode as the desktop stand-in for the Android AAR. */
    fun resolveTrustTunnelClientBinary(): Path {
        val fileName = trustTunnelFileName("client")
        return resolveBinary(
            fileName = fileName,
            resourceName = "native/$fileName",
            candidates = emptyList()
        )
    }

    /** Trust Tunnel's setup_wizard, used only to turn a `tt://` deep link into an `[endpoint]` TOML. */
    fun resolveTrustTunnelWizardBinary(): Path {
        val fileName = trustTunnelFileName("wizard")
        return resolveBinary(
            fileName = fileName,
            resourceName = "native/$fileName",
            candidates = emptyList()
        )
    }

    /** OpenFlux client (built from ../openflux by desktopApp's buildOpenFluxHost). */
    fun resolveOpenFluxBinary(): Path {
        val fileName = when (DesktopPaths.os) {
            DesktopOs.Linux -> "openflux-linux-${desktopArch()}"
            DesktopOs.Windows -> "openflux-windows-${desktopArch()}.exe"
            else -> error("OpenFlux is not bundled for ${DesktopPaths.os}")
        }
        return resolveBinary(fileName = fileName, resourceName = "native/$fileName", candidates = emptyList())
    }

    /** Mieru client (built from ../mieru by desktopApp's buildMieruHost). */
    fun resolveMieruBinary(): Path {
        val fileName = when (DesktopPaths.os) {
            DesktopOs.Linux -> "mieru-linux-${desktopArch()}"
            DesktopOs.Windows -> "mieru-windows-${desktopArch()}.exe"
            DesktopOs.MacOS -> "mieru-darwin-${desktopArch()}"
            else -> error("Mieru is not bundled for ${DesktopPaths.os}")
        }
        return resolveBinary(fileName = fileName, resourceName = "native/$fileName", candidates = emptyList())
    }

    /**
     * The csqtt core: the Go bridge (SOCKS5 over the netstack) and the Rust client it runs, both from
     * csqtt/prebuilt (copied in by desktopApp's copyCsqttHost). Returns (bridge, client).
     */
    fun resolveCsqttBinaries(): Pair<Path, Path> {
        val (os, ext) = when (DesktopPaths.os) {
            DesktopOs.Linux -> "linux" to ""
            DesktopOs.Windows -> "windows" to ".exe"
            else -> error("csqtt is not bundled for ${DesktopPaths.os}")
        }
        fun binary(kind: String): Path {
            val fileName = "$kind-$os-${desktopArch()}$ext"
            return resolveBinary(fileName = fileName, resourceName = "native/$fileName", candidates = emptyList())
        }
        return binary("csqtthost") to binary("csqtt")
    }

    /** snolc client (olcvpn-client/snolc/prebuilt, copied in by desktopApp's copySnolcHost). */
    fun resolveSnolcBinary(): Path {
        val fileName = when (DesktopPaths.os) {
            DesktopOs.Linux -> "snolc-linux-${desktopArch()}"
            DesktopOs.Windows -> "snolc-windows-${desktopArch()}.exe"
            else -> error("snolc is not bundled for ${DesktopPaths.os}")
        }
        return resolveBinary(fileName = fileName, resourceName = "native/$fileName", candidates = emptyList())
    }

    /**
     * Native Root/Admin DPI-bypass helper:
     * - Windows: `zapret-root-windows-<arch>.exe` + `WinDivert.dll` + `WinDivert64.sys`
     * - Linux: `zapret-root-linux-<arch>`
     *
     * Returns null when no root helper is bundled for the host OS/arch (e.g. macOS or Windows ARM64),
     * letting callers fall back cleanly to userspace Zapret.
     */
    fun resolveZapretRootBinary(): Path? = runCatching {
        when (DesktopPaths.os) {
            DesktopOs.Windows -> {
                val arch = desktopArch()
                if (arch != "amd64") return@runCatching null
                val fileName = "zapret-root-windows-$arch.exe"
                copyRuntimeAsset("WinDivert.dll")
                copyRuntimeAsset("WinDivert64.sys")
                resolveBinary(
                    fileName = fileName,
                    resourceName = "native/$fileName",
                    candidates = desktopNativeResourceCandidates(fileName)
                )
            }
            DesktopOs.Linux -> {
                val fileName = "zapret-root-linux-${desktopArch()}"
                resolveBinary(
                    fileName = fileName,
                    resourceName = "native/$fileName",
                    candidates = desktopNativeResourceCandidates(fileName)
                )
            }
            else -> null
        }
    }.getOrNull()

    private fun trustTunnelFileName(kind: String): String {
        return when (DesktopPaths.os) {
            DesktopOs.Linux -> "trusttunnel-$kind-linux-${desktopArch()}"
            DesktopOs.Windows -> "trusttunnel-$kind-windows-${desktopArch()}.exe"
            else -> error("Trust Tunnel is not bundled for ${DesktopPaths.os}")
        }
    }

    // Parallel callers (per-location pings) must not copy over each other's running .exe.
    private val resolveLock = Any()

    private fun resolveBinary(
        fileName: String,
        resourceName: String,
        candidates: List<Path>
    ): Path = synchronized(resolveLock) {
        val target = DesktopPaths.appDataDir().resolve("bin").resolve(fileName)
        Files.createDirectories(target.parent)

        fun copyOrKeep(source: () -> java.io.InputStream, fingerprint: String?, expectedSize: Long?) {
            if (isUpToDate(target, fileName, fingerprint, expectedSize)) {
                makeExecutable(target)
                return
            }
            try {
                copyStreamAtomic(source, target)
                writeStamp(target.parent, fileName, fingerprint)
            } catch (e: java.io.IOException) {
                if (!Files.isRegularFile(target)) throw e
            }
            makeExecutable(target)
        }

        val resourceUrl = javaClass.classLoader.getResource(resourceName)
        if (resourceUrl != null) {
            val meta = resourceMeta(resourceUrl)
            copyOrKeep({ openResourceStream(resourceUrl, resourceName) }, meta.fingerprint, meta.size)
            return@synchronized target
        }

        candidates.firstOrNull { it.exists() }?.let { candidate ->
            val meta = fileMeta(candidate)
            copyOrKeep({ Files.newInputStream(candidate) }, meta.fingerprint, meta.size)
            return@synchronized target
        }

        error("Bundled native binary is missing: $resourceName")
    }

    /**
     * Unpacks a native library (e.g. `yptuncore` / `libolcrtc`) once into `%APPDATA%\YPtun\bin\` and
     * reuses that cached copy across launches as long as its bundled JAR CRC/size matches. Falls back
     * to a stamp-suffixed copy in `bin/` only if the default filename is locked by another process.
     */
    fun ensureCachedNativeLibrary(fileName: String, resourceName: String = "native/$fileName"): Path? =
        synchronized(resolveLock) {
            val resourceUrl = javaClass.classLoader.getResource(resourceName) ?: return@synchronized null
            val binDir = DesktopPaths.appDataDir().resolve("bin")
            Files.createDirectories(binDir)
            val meta = resourceMeta(resourceUrl)
            val primary = binDir.resolve(fileName)
            if (isUpToDate(primary, fileName, meta.fingerprint, meta.size)) {
                makeExecutable(primary)
                return@synchronized primary
            }
            val copiedPrimary = runCatching {
                copyStreamAtomic({ openResourceStream(resourceUrl, resourceName) }, primary)
                writeStamp(binDir, fileName, meta.fingerprint)
                makeExecutable(primary)
            }.isSuccess
            if (copiedPrimary) return@synchronized primary

            // If primary DLL is locked by another running YPtun copy during an upgrade, keep a
            // content-stamped copy inside bin/ rather than creating orphaned temp files every launch.
            val suffix = meta.fingerprint?.replace(":", "-") ?: "alt"
            val dot = fileName.lastIndexOf('.')
            val versionedName = if (dot > 0) {
                "${fileName.substring(0, dot)}-$suffix${fileName.substring(dot)}"
            } else {
                "$fileName-$suffix"
            }
            val fallback = binDir.resolve(versionedName)
            if (isUpToDate(fallback, versionedName, meta.fingerprint, meta.size)) {
                makeExecutable(fallback)
                return@synchronized fallback
            }
            copyStreamAtomic({ openResourceStream(resourceUrl, resourceName) }, fallback)
            writeStamp(binDir, versionedName, meta.fingerprint)
            makeExecutable(fallback)
            fallback
        }

    private fun copyDataFile(fileName: String, targetDir: Path) {
        val target = targetDir.resolve(fileName)
        val resourceName = "olcrtc-data/$fileName"
        val stampName = "data-$fileName"
        val resourceUrl = javaClass.classLoader.getResource(resourceName)
        if (resourceUrl != null) {
            val meta = resourceMeta(resourceUrl)
            if (isUpToDate(target, stampName, meta.fingerprint, meta.size, targetDir)) return
            copyStreamAtomic({ openResourceStream(resourceUrl, resourceName) }, target)
            writeStamp(targetDir, stampName, meta.fingerprint)
            return
        }

        olcRtcDataSourceCandidates(fileName).firstOrNull { it.exists() }?.let { candidate ->
            val meta = fileMeta(candidate)
            if (isUpToDate(target, stampName, meta.fingerprint, meta.size, targetDir)) return
            copyStreamAtomic({ Files.newInputStream(candidate) }, target)
            writeStamp(targetDir, stampName, meta.fingerprint)
            return
        }

        error("Bundled olcRTC data file is missing: $resourceName")
    }

    fun hevSocks5TunnelFileName(): String {
        return when (DesktopPaths.os) {
            DesktopOs.Linux -> "hev-socks5-tunnel-linux-${desktopArch()}"
            else -> error("hev-socks5-tunnel desktop binary is only used for TUN mode")
        }
    }

    fun windowsTun2SocksFileName(): String {
        return when (DesktopPaths.os) {
            DesktopOs.Windows -> "tun2socks-windows-${desktopArch()}.exe"
            else -> error("tun2socks desktop binary is only used for Windows TUN mode")
        }
    }

    private fun desktopArch(): String {
        return when (DesktopPaths.arch) {
            "x86_64", "amd64" -> "amd64"
            "aarch64", "arm64" -> "arm64"
            else -> error("Unsupported desktop architecture: ${DesktopPaths.arch}")
        }
    }

    private fun olcRtcSourceCandidates(fileName: String): List<Path> {
        val explicitBinary = System.getenv("OLCRTC_BINARY")?.takeIf { it.isNotBlank() }?.let { Path(it) }
        val explicitRepo = System.getenv("OLCRTC_REPO")?.takeIf { it.isNotBlank() }?.let { Path(it) }
        val defaultRepo = Path("..").resolve("olcrtc")
        return listOfNotNull(
            explicitBinary,
            explicitRepo
        ).flatMap { repoOrBinary ->
            if (repoOrBinary.fileName?.toString() == fileName || repoOrBinary.fileName?.toString() == fileName.removeSuffix(".exe")) {
                listOf(repoOrBinary)
            } else {
                repoCandidates(repoOrBinary, fileName)
            }
        } + repoCandidates(defaultRepo, fileName)
    }

    private fun olcRtcDataSourceCandidates(fileName: String): List<Path> {
        val explicitRepo = System.getenv("OLCRTC_REPO")?.takeIf { it.isNotBlank() }?.let { Path(it) }
        val defaultRepo = Path("..").resolve("olcrtc")
        return listOfNotNull(explicitRepo, defaultRepo).map { repo ->
            repo.resolve("data").resolve(fileName)
        }
    }

    private fun repoCandidates(repo: Path, fileName: String): List<Path> {
        return listOf(
            repo.resolve("build").resolve(fileName),
            repo.resolve(fileName.removeSuffix(".exe")),
            repo.resolve("olcrtc")
        )
    }

    private fun hevSocks5TunnelSourceCandidates(fileName: String): List<Path> {
        val explicitBinary = System.getenv("HEV_SOCKS5_TUNNEL_BINARY")?.takeIf { it.isNotBlank() }?.let { Path(it) }
        return listOfNotNull(explicitBinary) + projectRootCandidates().flatMap { root ->
            val sourceBin = root.resolve("androidApp").resolve("src").resolve("main")
                .resolve("jni").resolve("hev-socks5-tunnel").resolve("bin")
            listOf(
                root.resolve("desktopApp").resolve("build").resolve("generated")
                    .resolve("desktopNativeResources").resolve("native").resolve(fileName),
                root.resolve("build").resolve("generated").resolve("desktopNativeResources")
                    .resolve("native").resolve(fileName),
                sourceBin.resolve("hev-socks5-tunnel.exe"),
                sourceBin.resolve("hev-socks5-tunnel")
            )
        }.distinct()
    }

    private fun windowsTun2SocksSourceCandidates(fileName: String): List<Path> {
        val explicitBinary = System.getenv("TUN2SOCKS_BINARY")?.takeIf { it.isNotBlank() }?.let { Path(it) }
        return listOfNotNull(explicitBinary) + desktopNativeResourceCandidates(fileName)
    }

    private fun copyRuntimeAsset(fileName: String): Path = synchronized(resolveLock) {
        val target = DesktopPaths.appDataDir().resolve("bin").resolve(fileName)
        Files.createDirectories(target.parent)
        val resourceName = "native/$fileName"
        fun copyAssetStream(source: () -> java.io.InputStream, fingerprint: String?, expectedSize: Long?) {
            if (isUpToDate(target, fileName, fingerprint, expectedSize)) return
            try {
                copyStreamAtomic(source, target)
                writeStamp(target.parent, fileName, fingerprint)
            } catch (e: java.io.IOException) {
                if (!Files.isRegularFile(target)) throw e
            }
        }
        val resourceUrl = javaClass.classLoader.getResource(resourceName)
        if (resourceUrl != null) {
            val meta = resourceMeta(resourceUrl)
            copyAssetStream({ openResourceStream(resourceUrl, resourceName) }, meta.fingerprint, meta.size)
            return@synchronized target
        }

        desktopNativeResourceCandidates(fileName)
            .firstOrNull { it.exists() }
            ?.let { candidate ->
                val meta = fileMeta(candidate)
                copyAssetStream({ Files.newInputStream(candidate) }, meta.fingerprint, meta.size)
                return@synchronized target
            }

        error("Bundled runtime asset is missing: $resourceName")
    }

    private data class AssetMeta(val fingerprint: String?, val size: Long?)

    private fun resourceMeta(url: java.net.URL): AssetMeta {
        if (url.protocol == "jar") {
            runCatching {
                val conn = url.openConnection() as? java.net.JarURLConnection
                val entry = conn?.jarEntry
                if (entry != null && entry.size >= 0) {
                    return AssetMeta("${entry.size}:${entry.crc}", entry.size)
                }
            }
        } else if (url.protocol == "file") {
            runCatching {
                return fileMeta(Path.of(url.toURI()))
            }
        }
        return runCatching {
            val conn = url.openConnection()
            val len = conn.contentLengthLong.takeIf { it > 0 }
            val mod = conn.lastModified.takeIf { it > 0 } ?: 0L
            AssetMeta(len?.let { "$it:$mod" }, len)
        }.getOrDefault(AssetMeta(null, null))
    }

    private fun fileMeta(path: Path): AssetMeta = runCatching {
        val size = Files.size(path)
        val mtime = Files.getLastModifiedTime(path).toMillis()
        AssetMeta("$size:$mtime", size)
    }.getOrDefault(AssetMeta(null, null))

    private fun openResourceStream(url: java.net.URL, resourceName: String): java.io.InputStream =
        javaClass.classLoader.getResourceAsStream(resourceName) ?: url.openStream()

    private fun isUpToDate(
        target: Path,
        stampKey: String,
        fingerprint: String?,
        expectedSize: Long?,
        stampDirBase: Path = target.parent,
    ): Boolean {
        if (fingerprint == null || !Files.isRegularFile(target)) return false
        if (expectedSize != null && runCatching { Files.size(target) != expectedSize }.getOrDefault(true)) {
            return false
        }
        val stampFile = stampDirBase.resolve(".stamps").resolve("$stampKey.stamp")
        return runCatching { Files.isRegularFile(stampFile) && Files.readString(stampFile) == fingerprint }
            .getOrDefault(false)
    }

    private fun writeStamp(stampDirBase: Path, stampKey: String, fingerprint: String?) {
        if (fingerprint == null) return
        runCatching {
            val dir = stampDirBase.resolve(".stamps")
            Files.createDirectories(dir)
            Files.writeString(dir.resolve("$stampKey.stamp"), fingerprint)
        }
    }

    private fun copyStreamAtomic(source: () -> java.io.InputStream, target: Path) {
        val tmp = Files.createTempFile(target.parent, target.fileName.toString(), ".tmp")
        try {
            source().use { Files.copy(it, tmp, StandardCopyOption.REPLACE_EXISTING) }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.io.IOException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun makeExecutable(path: Path) {
        if (DesktopPaths.os != DesktopOs.Windows) {
            path.toFile().setExecutable(true, true)
        }
    }

    private fun desktopNativeResourceCandidates(fileName: String): List<Path> {
        return projectRootCandidates().flatMap { root ->
            listOf(
                root.resolve("desktopApp").resolve("build").resolve("generated")
                    .resolve("desktopNativeResources").resolve("native").resolve(fileName),
                root.resolve("build").resolve("generated").resolve("desktopNativeResources")
                    .resolve("native").resolve(fileName)
            )
        }.distinct()
    }

    private fun projectRootCandidates(): List<Path> {
        val cwd = Path("").toAbsolutePath().normalize()
        return generateSequence(cwd) { it.parent }
            .take(5)
            .toList()
    }
}
