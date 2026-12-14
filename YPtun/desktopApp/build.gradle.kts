import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.internal.os.OperatingSystem
import org.gradle.api.tasks.bundling.Zip
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.URI
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":sharedUI"))
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.jna)
    implementation(libs.jna.platform) // Win32 RegisterHotKey for the global hotkey
    implementation(libs.zxing.core)
    // Material icons used by the custom tray menu (sharedUI keeps them internal).
    implementation(compose.materialIconsExtended)
    // Native StatusNotifierItem tray on Linux (java.awt.SystemTray only speaks the legacy XEmbed
    // protocol, which most Wayland-native panels don't implement at all).
    implementation(libs.compose.native.tray)
}

abstract class DownloadFileTask : DefaultTask() {
    @get:Input
    abstract val sourceUrl: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun download() {
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        URI(sourceUrl.get())
            .toURL()
            .openStream()
            .use { input ->
                output.outputStream().use { outputStream ->
                    input.copyTo(outputStream)
                }
            }
    }
}

abstract class ExtractZipEntryTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val zipFile: RegularFileProperty

    @get:Input
    abstract val entrySuffix: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun extract() {
        val zip = zipFile.get().asFile
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()

        ZipFile(zip).use { archive ->
            val entry = archive.entries().asSequence()
                .firstOrNull { it.name.endsWith(entrySuffix.get()) }
                ?: error("${entrySuffix.get()} entry was not found in ${zip.absolutePath}")

            archive.getInputStream(entry).use { input ->
                output.outputStream().use { outputStream ->
                    input.copyTo(outputStream)
                }
            }
        }
    }
}

/**
 * Pulls one entry out of a .tar.gz. The JDK has gzip but no tar, and the build script has no
 * commons-compress on its classpath, so the (trivial) tar header is read by hand: 512-byte header
 * blocks, name at 0, size as octal at 124, payload padded up to the next 512-byte boundary. Good
 * enough for the release archives we consume, which are flat and use short paths (no GNU longname).
 */
abstract class ExtractTarGzEntryTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val tarGzFile: RegularFileProperty

    @get:Input
    abstract val entrySuffix: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun extract() {
        val archive = tarGzFile.get().asFile
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()

        GZIPInputStream(archive.inputStream().buffered()).use { input ->
            val header = ByteArray(512)
            while (true) {
                if (input.readNBytes(header, 0, 512) != 512) break
                // Two consecutive zero blocks terminate the archive; one is enough to stop here.
                if (header.all { it == 0.toByte() }) break

                val name = String(header, 0, 100, Charsets.UTF_8).substringBefore('\u0000')
                val size = String(header, 124, 12, Charsets.UTF_8)
                    .trim('\u0000', ' ')
                    .ifEmpty { "0" }
                    .toLong(8)

                if (name.endsWith(entrySuffix.get())) {
                    output.outputStream().use { out ->
                        var remaining = size
                        val buffer = ByteArray(64 * 1024)
                        while (remaining > 0) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (read <= 0) error("Truncated archive: ${archive.absolutePath}")
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                    return
                }

                // Skip the payload plus its padding to land on the next header.
                var toSkip = size + ((512 - size % 512) % 512)
                while (toSkip > 0) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0) error("Truncated archive: ${archive.absolutePath}")
                    toSkip -= skipped
                }
            }
        }

        error("${entrySuffix.get()} entry was not found in ${archive.absolutePath}")
    }
}

/**
 * Copies one file out of a Go module in the local module cache.
 *
 * Used for cronet's shared library (NaïveProxy): it is published as a per-platform Go module whose
 * only real content is the binary, and `go list -m -f {{.Dir}}` is the supported way to ask where
 * the cache put it.
 */
abstract class CopyGoModuleFileTask : DefaultTask() {
    @get:Input
    abstract val moduleName: Property<String>

    @get:Input
    abstract val fileName: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val goModFile: RegularFileProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun copy() {
        val workDir = goModFile.get().asFile.parentFile
        val process = ProcessBuilder("go", "list", "-m", "-f", "{{.Dir}}", moduleName.get())
            .directory(workDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        check(process.waitFor() == 0 && output.isNotEmpty()) {
            "go list -m ${moduleName.get()} failed: $output"
        }
        val source = File(output.lines().last().trim(), fileName.get())
        check(source.isFile) { "${source.absolutePath} not found in the Go module cache" }
        val target = outputFile.get().asFile
        target.parentFile.mkdirs()
        source.copyTo(target, overwrite = true)
    }
}

abstract class VerifyNativeResourcesTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resourcesDir: DirectoryProperty

    @get:Input
    abstract val requiredPaths: ListProperty<String>

    @TaskAction
    fun verify() {
        val root = resourcesDir.get().asFile
        val missing = requiredPaths.get()
            .map { root.resolve(it) }
            .filterNot { it.isFile }

        require(missing.isEmpty()) {
            "Missing desktop native resources:\n" +
                    missing.joinToString(separator = "\n") { "- ${it.relativeTo(root).invariantSeparatorsPath}" }
        }
    }
}

val defaultOlcRtcRepo = rootProject.layout.projectDirectory.asFile.parentFile
    .resolve("olcrtc")
    .absolutePath
val olcrtcRepo = providers.environmentVariable("OLCRTC_REPO")
    .orElse(defaultOlcRtcRepo)
val olcrtcRepoDir = olcrtcRepo.map { rootProject.file(it) }
val generatedNativeResources = layout.buildDirectory.dir("generated/desktopNativeResources")
val hevSocks5TunnelSourceDir = rootProject.layout.projectDirectory.dir("androidApp/src/main/jni/hev-socks5-tunnel")
val currentBuildOs = OperatingSystem.current()
val desktopPackageName = "YPtun"
val desktopPackageVersion = providers.gradleProperty("olcbox.version").orElse("1.0.0").get()
val tun2SocksVersion = "2.6.0"
val wintunVersion = "0.14.1"

val currentBuildTargetFormats = when {
    currentBuildOs.isMacOsX -> arrayOf(TargetFormat.Dmg)
    currentBuildOs.isWindows -> arrayOf(TargetFormat.Exe, TargetFormat.Msi)
    // Deb is the shipped Linux installer (Debian + Ubuntu). AppImage stays for the existing
    // packageReleaseLinuxAppImage path so nothing that relied on it breaks.
    currentBuildOs.isLinux -> arrayOf(TargetFormat.Deb, TargetFormat.AppImage)
    else -> emptyArray()
}

fun desktopArchName(arch: String): String = when (arch.lowercase()) {
    "x86_64", "amd64" -> "amd64"
    "aarch64", "arm64" -> "arm64"
    else -> error("Unsupported desktop architecture: $arch")
}

fun shellQuote(value: String): String = "'${value.replace("'", "'\"'\"'")}'"

val hostDesktopArch = desktopArchName(System.getProperty("os.arch"))

// AdGuard Trust Tunnel CLI client. Android links the prebuilt AAR (libtrusttunnel_android.so), which
// is Android-only, so desktop uses the official release binaries instead and drives them as a
// subprocess in SOCKS-only mode — the same shape as the olcrtc/hev-socks5-tunnel assets. The archive
// also carries setup_wizard, which is how a tt:// deep link gets decoded without the AAR's
// DeepLink.decode. Releases name architectures the GNU way, hence the mapping below.
val trustTunnelVersion = "1.1.11"
val trustTunnelArch = when (hostDesktopArch) {
    "amd64" -> "x86_64"
    "arm64" -> "aarch64"
    else -> error("Unsupported desktop architecture for Trust Tunnel: $hostDesktopArch")
}

fun registerOlcRtcBuildTask(
    taskName: String,
    goos: String,
    goarch: String,
    outputName: String
) = tasks.register<Exec>(taskName) {
    val outputFile = generatedNativeResources.map { it.file("native/$outputName") }

    // Without an input the task is "up to date" for as long as the output file merely
    // exists, so a re-vendored olcrtc would ship as a weeks-old binary.
    inputs.dir(olcrtcRepoDir.get())
    outputs.file(outputFile)
    workingDir = olcrtcRepoDir.get()
    environment("GOOS", goos)
    environment("GOARCH", goarch)
    environment("CGO_ENABLED", "0")
    commandLine(
        "go",
        "build",
        "-trimpath",
        "-ldflags",
        "-s -w",
        "-o",
        outputFile.get().asFile.absolutePath,
        "./cmd/olcrtc"
    )

    doFirst {
        outputFile.get().asFile.parentFile.mkdirs()
    }
}

fun registerOlcRtcLibraryBuildTask(
    taskName: String,
    goos: String,
    goarch: String,
    outputName: String
) = tasks.register<Exec>(taskName) {
    val outputFile = generatedNativeResources.map { it.file("native/$outputName") }

    // Without an input the task is "up to date" for as long as the output file merely
    // exists, so a re-vendored olcrtc would ship as a weeks-old binary.
    inputs.dir(olcrtcRepoDir.get())
    outputs.file(outputFile)
    workingDir = olcrtcRepoDir.get()
    environment("GOOS", goos)
    environment("GOARCH", goarch)
    environment("CGO_ENABLED", "1")
    commandLine(
        "go",
        "build",
        "-buildmode=c-shared",
        "-trimpath",
        "-ldflags",
        "-s -w",
        "-o",
        outputFile.get().asFile.absolutePath,
        "./cmd/olcrtc-cgo"
    )

    doFirst {
        outputFile.get().asFile.parentFile.mkdirs()
    }
}

val buildOlcRtcDarwinArm64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcDarwinArm64",
    goos = "darwin",
    goarch = "arm64",
    outputName = "olcrtc-darwin-arm64"
)

val buildOlcRtcDarwinAmd64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcDarwinAmd64",
    goos = "darwin",
    goarch = "amd64",
    outputName = "olcrtc-darwin-amd64"
)

val buildOlcRtcWindowsAmd64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcWindowsAmd64",
    goos = "windows",
    goarch = "amd64",
    outputName = "olcrtc-windows-amd64.exe"
)

val buildOlcRtcWindowsArm64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcWindowsArm64",
    goos = "windows",
    goarch = "arm64",
    outputName = "olcrtc-windows-arm64.exe"
)

val buildOlcRtcLinuxAmd64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcLinuxAmd64",
    goos = "linux",
    goarch = "amd64",
    outputName = "olcrtc-linux-amd64"
)

val buildOlcRtcLinuxArm64 = registerOlcRtcBuildTask(
    taskName = "buildOlcRtcLinuxArm64",
    goos = "linux",
    goarch = "arm64",
    outputName = "olcrtc-linux-arm64"
)

val buildOlcRtcLibDarwinArm64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibDarwinArm64",
    goos = "darwin",
    goarch = "arm64",
    outputName = "libolcrtc-darwin-arm64.dylib"
)

val buildOlcRtcLibDarwinAmd64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibDarwinAmd64",
    goos = "darwin",
    goarch = "amd64",
    outputName = "libolcrtc-darwin-amd64.dylib"
)

val buildOlcRtcLibLinuxAmd64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibLinuxAmd64",
    goos = "linux",
    goarch = "amd64",
    outputName = "libolcrtc-linux-amd64.so"
)

val buildOlcRtcLibLinuxArm64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibLinuxArm64",
    goos = "linux",
    goarch = "arm64",
    outputName = "libolcrtc-linux-arm64.so"
)

val buildOlcRtcLibWindowsAmd64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibWindowsAmd64",
    goos = "windows",
    goarch = "amd64",
    outputName = "olcrtc-windows-amd64.dll"
)

val buildOlcRtcLibWindowsArm64 = registerOlcRtcLibraryBuildTask(
    taskName = "buildOlcRtcLibWindowsArm64",
    goos = "windows",
    goarch = "arm64",
    outputName = "olcrtc-windows-arm64.dll"
)

// The name/surname override lists the olcrtc binary loads over its embedded ones
// (loadNameOverrides in cmd/olcrtc). Upstream moved them from data/ to
// internal/names/data/ next to the //go:embed that owns them; the re-vendor in PR #28
// therefore emptied this copy and verifyDesktopNativeResources refused to package.
val copyOlcRtcDataAssets = tasks.register<Copy>("copyOlcRtcDataAssets") {
    from(olcrtcRepoDir.map { it.resolve("internal/names/data") }) {
        include("names", "surnames")
    }
    into(generatedNativeResources.map { it.dir("olcrtc-data") })
}

// OpenFlux client (TCP tunnel over Yandex Docs / MAX WebRTC), vendored at ../openflux and driven as a
// subprocess — its transports are young code whose panics must not take the app down with them. Pure
// Go (CGO off): the desktop Go resolver works without cgo, unlike Android's.
val openfluxRepoDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("openflux")
val buildOpenFluxHost = tasks.register<Exec>("buildOpenFluxHost") {
    val goos = when {
        currentBuildOs.isWindows -> "windows"
        currentBuildOs.isMacOsX -> "darwin"
        else -> "linux"
    }
    val suffix = if (currentBuildOs.isWindows) ".exe" else ""
    val outputFile = generatedNativeResources.map { it.file("native/openflux-$goos-$hostDesktopArch$suffix") }
    inputs.files(fileTree(openfluxRepoDir) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") })
    outputs.file(outputFile)
    workingDir = openfluxRepoDir
    environment("GOOS", goos)
    environment("GOARCH", hostDesktopArch)
    environment("CGO_ENABLED", "0")
    commandLine("go", "build", "-trimpath", "-ldflags", "-s -w -checklinkname=0",
        "-o", outputFile.get().asFile.absolutePath, ".")
    doFirst { outputFile.get().asFile.parentFile.mkdirs() }
}

// Mieru client executable (../mieru/cmd/mieru), driven as a SOCKS5 subprocess on Desktop. Pure Go (CGO=0).
val mieruRepoDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("mieru")
val buildMieruHost = tasks.register<Exec>("buildMieruHost") {
    val goos = when {
        currentBuildOs.isWindows -> "windows"
        currentBuildOs.isMacOsX -> "darwin"
        else -> "linux"
    }
    val suffix = if (currentBuildOs.isWindows) ".exe" else ""
    val outputFile = generatedNativeResources.map { it.file("native/mieru-$goos-$hostDesktopArch$suffix") }
    inputs.files(fileTree(mieruRepoDir) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") })
    outputs.file(outputFile)
    workingDir = mieruRepoDir
    environment("GOOS", goos)
    environment("GOARCH", hostDesktopArch)
    environment("CGO_ENABLED", "0")
    commandLine("go", "build", "-trimpath", "-ldflags", "-s -w", "-o", outputFile.get().asFile.absolutePath, "./cmd/mieru")
    doFirst { outputFile.get().asFile.parentFile.mkdirs() }
}

// snolc client: the vendored Rust engine with every module linked in (../snolc, prebuilt by
// snolc/build-all.sh — Rust 1.98.1 isn't a CI requirement). Copied only where a build exists for the host.
val snolcPrebuiltDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("snolc/prebuilt")
val snolcHostName: String? = run {
    val suffix = if (currentBuildOs.isWindows) ".exe" else ""
    val osName = if (currentBuildOs.isWindows) "windows" else if (currentBuildOs.isMacOsX) null else "linux"
    osName?.let { "snolc-$it-$hostDesktopArch$suffix" }?.takeIf { snolcPrebuiltDir.resolve(it).isFile }
}
val copySnolcHost = tasks.register<Copy>("copySnolcHost") {
    enabled = snolcHostName != null // not onlyIf{}: a lambda over script state breaks the configuration cache
    from(snolcPrebuiltDir) { include(snolcHostName ?: "none") }
    into(generatedNativeResources.map { it.dir("native") })
}

// csqtt core: the Rust client + its Go bridge (../csqtt/prebuilt, built by csqtt/build-all.sh). Copied only
// where a build exists for the host.
val csqttPrebuiltDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("csqtt/prebuilt")
val csqttHostNames: List<String> = run {
    val suffix = if (currentBuildOs.isWindows) ".exe" else ""
    val osName = if (currentBuildOs.isWindows) "windows" else if (currentBuildOs.isMacOsX) null else "linux"
    osName?.let { os -> listOf("csqtt", "csqtthost").map { "$it-$os-$hostDesktopArch$suffix" } }
        ?.takeIf { names -> names.all { csqttPrebuiltDir.resolve(it).isFile } }
        ?: emptyList()
}
val copyCsqttHost = tasks.register<Copy>("copyCsqttHost") {
    enabled = csqttHostNames.isNotEmpty() // not onlyIf{}: a lambda over script state breaks the configuration cache
    from(csqttPrebuiltDir) { include(csqttHostNames.ifEmpty { listOf("none") }) }
    into(generatedNativeResources.map { it.dir("native") })
}

val desktopNativeAssetTasks = mutableListOf<Any>(
    copyCsqttHost,
    copySnolcHost,
    buildOpenFluxHost,
    buildMieruHost,
    buildOlcRtcDarwinArm64,
    buildOlcRtcDarwinAmd64,
    buildOlcRtcWindowsAmd64,
    buildOlcRtcWindowsArm64,
    buildOlcRtcLinuxAmd64,
    buildOlcRtcLinuxArm64,
    buildOlcRtcLibDarwinArm64,
    buildOlcRtcLibDarwinAmd64,
    buildOlcRtcLibLinuxAmd64,
    buildOlcRtcLibLinuxArm64,
    buildOlcRtcLibWindowsAmd64,
    buildOlcRtcLibWindowsArm64,
    copyOlcRtcDataAssets
)
val hostDesktopNativeAssetTasks = mutableListOf<Any>(
    copyOlcRtcDataAssets,
    copyCsqttHost,
    copySnolcHost,
    buildOpenFluxHost,
    buildMieruHost
)

when {
    currentBuildOs.isMacOsX -> when (hostDesktopArch) {
        "amd64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcDarwinAmd64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibDarwinAmd64)
        }
        "arm64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcDarwinArm64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibDarwinArm64)
        }
    }
    currentBuildOs.isWindows -> when (hostDesktopArch) {
        "amd64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcWindowsAmd64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibWindowsAmd64)
        }
        "arm64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcWindowsArm64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibWindowsArm64)
        }
    }
    currentBuildOs.isLinux -> when (hostDesktopArch) {
        "amd64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcLinuxAmd64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibLinuxAmd64)
        }
        "arm64" -> {
            hostDesktopNativeAssetTasks.add(buildOlcRtcLinuxArm64)
            hostDesktopNativeAssetTasks.add(buildOlcRtcLibLinuxArm64)
        }
    }
}

if (currentBuildOs.isLinux) {
    val buildHevSocks5TunnelLinux = tasks.register<Exec>("buildHevSocks5TunnelLinux") {
        val outputFile = generatedNativeResources.map {
            it.file("native/hev-socks5-tunnel-linux-$hostDesktopArch")
        }
        val output = outputFile.get().asFile

        outputs.file(outputFile)
        workingDir = hevSocks5TunnelSourceDir.asFile
        commandLine(
            "sh",
            "-c",
            "mkdir -p ${shellQuote(output.parentFile.absolutePath)} && make clean exec && install -m 0755 bin/hev-socks5-tunnel ${shellQuote(output.absolutePath)}"
        )
    }
    desktopNativeAssetTasks.add(buildHevSocks5TunnelLinux)
    hostDesktopNativeAssetTasks.add(buildHevSocks5TunnelLinux)

    val zapretRootSourceDir = rootProject.layout.projectDirectory.dir("androidApp/src/main/jni/zapret_root")
    val buildZapretRootLinux = tasks.register<Exec>("buildZapretRootLinux") {
        val outputFile = generatedNativeResources.map {
            it.file("native/zapret-root-linux-$hostDesktopArch")
        }
        val output = outputFile.get().asFile
        val srcDir = zapretRootSourceDir.asFile

        inputs.files(
            srcDir.resolve("zapret_root.c"),
            srcDir.resolve("zapret_dpi_common.h"),
        )
        outputs.file(outputFile)
        commandLine(
            "sh",
            "-c",
            "mkdir -p ${shellQuote(output.parentFile.absolutePath)} && \${CC:-gcc} -O2 -s -I ${shellQuote(srcDir.absolutePath)} ${shellQuote(srcDir.resolve("zapret_root.c").absolutePath)} -o ${shellQuote(output.absolutePath)} && chmod 0755 ${shellQuote(output.absolutePath)}"
        )
    }
    desktopNativeAssetTasks.add(buildZapretRootLinux)
    hostDesktopNativeAssetTasks.add(buildZapretRootLinux)
}

// yptuncore: every proxy core (sing-box/OpenVPN, xray, AmneziaWG, Hysteria2, VK-TURN, olcrtc) compiled
// into ONE c-shared library from cores/cmd/yptuncore, consumed from jvmMain via JNA. Mirrors the
// Android gomobile AAR (one shared Go runtime). Same build tags as the Android libbox build.
// with_quic is NOT an optional extra: without it sing-box still registers hysteria/hysteria2/TUIC,
// but as stubs that fail every dial with ErrQUICNotIncluded (see sing-box include/quic_stub.go), and
// DNS-over-QUIC/HTTP3 go with them. It was dropped here back when it clashed with xray-core's quic
// fork; sing-box 1.13 moved to sagernet/quic-go v0.59 (qpack v0.6) and the clash is gone, which is
// why sharedUI already ships it.
//
// with_naive_outbound (NaïveProxy) rides on with_purego, which is what makes it work on desktop at
// all. The earlier attempt used the default cgo path and was blocked on BOTH targets: on Windows the
// cronet windows_* modules ship no static archive, and on Linux libcronet.a is built with CREL
// relocations (`.crel.text`) that the GNU ld on ubuntu-22.04 (binutils 2.38) rejects outright.
// with_purego sidesteps both: cronet is then a SHARED library (libcronet.dll / libcronet.so) loaded
// at runtime, so nothing is statically linked. Its loader finds the library by name in the exe
// directory / PATH / LD_LIBRARY_PATH, none of which reach inside our app jar — so the library is
// bundled as a native resource, unpacked next to the other natives, and the core is pointed at that
// directory via YpAddNativeSearchPath (see copyCronet* below and DesktopNativeAssets).
//
// Android is unaffected: it links cronet's android_* archives with the NDK toolchain.
val ypTunCoreBuildTags =
    "with_gvisor,with_dhcp,with_wireguard,with_utls,with_clash_api,with_quic," +
        "with_naive_outbound,with_openvpn,with_purego"
val coresRepoDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("cores")

// sing-box version embedded via ldflags (-X constant.Version); otherwise YpSbVersion() reports
// "unknown" and the settings screen has to guess. Читается ИЗ вендоренного дерева (первый заголовок
// docs/changelog.md), как и в sharedUI: вбитая руками константа уже разъезжалась — ядро обновили до
// 1.13.19, а в настройках висела 1.13.18.
val singboxRepoDir = rootProject.layout.projectDirectory.asFile.parentFile.resolve("sing-box")
val ypTunCoreSingboxVersion: String = providers
    .fileContents(objects.fileProperty().fileValue(singboxRepoDir.resolve("docs/changelog.md")))
    .asText
    .map { text ->
        text.lineSequence()
            .mapNotNull { Regex("""^####\s+(\d+\.\d+\.\d+\S*)\s*$""").find(it.trim())?.groupValues?.get(1) }
            .firstOrNull() ?: "unknown"
    }
    .getOrElse("unknown")

/**
 * cronet, NaïveProxy's engine, taken from the Go module cache and shipped as a native resource.
 * The core's `with_purego` loader opens it by name at dial time (see ypTunCoreBuildTags).
 */
fun registerCronetCopyTask(goos: String, goarch: String, fileName: String) =
    tasks.register<CopyGoModuleFileTask>(
        "copyCronet${goos.replaceFirstChar { it.uppercase() }}${goarch.replaceFirstChar { it.uppercase() }}"
    ) {
        moduleName.set("github.com/sagernet/cronet-go/lib/${goos}_$goarch")
        this.fileName.set(fileName)
        goModFile.set(layout.file(provider { coresRepoDir.resolve("go.mod") }))
        outputFile.set(generatedNativeResources.map { it.file("native/$fileName") })
    }

fun registerYpTunCoreBuildTask(
    taskName: String,
    goos: String,
    goarch: String,
    outputName: String
) = tasks.register<Exec>(taskName) {
    val outputFile = generatedNativeResources.map { it.file("native/$outputName") }

    inputs.dir(coresRepoDir.resolve("cmd"))
    // cmd/yptuncore is only the C-ABI wrapper; the cores live in coreapi (shared with iOS).
    inputs.dir(coresRepoDir.resolve("coreapi"))
    inputs.dir(coresRepoDir.resolve("sstp"))
    inputs.file(coresRepoDir.resolve("go.mod"))
    // olcrtc/mobile is compiled into this core through the path-replace in
    // cores/go.mod, so a core re-sync has to invalidate it as well.
    inputs.dir(olcrtcRepoDir.get())
    // ...и ровно так же в ядро линкуются ОСТАЛЬНЫЕ соседние модули из replace-директив cores/go.mod.
    // Без них правка, скажем, в awgproxy или free-turn-proxy не инвалидировала задачу: десктоп молча
    // переиспользовал старую .so/.dll, и починка, уже уехавшая в Android, до ПК не доезжала вовсе.
    // Тот же класс граблей, что был с olcrtc (строкой выше). Только .go/go.mod — остальное в сборку
    // не попадает и хеширование не удорожает.
    listOf("free-turn-proxy", "awgproxy", "wdtt", "masterdns", "sing-box", "xray-core", "amneziawg-go")
        .map { coresRepoDir.resolveSibling(it) }
        .filter { it.isDirectory }
        .forEach { module ->
            inputs.files(
                fileTree(module) {
                    include("**/*.go", "**/go.mod", "**/go.sum")
                    exclude("**/testdata/**", "**/*_test.go")
                }
            )
        }
    inputs.property("tags", ypTunCoreBuildTags)
    inputs.property("singboxVersion", ypTunCoreSingboxVersion)
    outputs.file(outputFile)
    workingDir = coresRepoDir
    environment("GOOS", goos)
    environment("GOARCH", goarch)
    environment("CGO_ENABLED", "1")
    commandLine(
        "go",
        "build",
        "-buildmode=c-shared",
        "-trimpath",
        "-tags",
        ypTunCoreBuildTags,
        "-ldflags",
        "-X github.com/sagernet/sing-box/constant.Version=$ypTunCoreSingboxVersion -s -w",
        "-o",
        outputFile.get().asFile.absolutePath,
        "./cmd/yptuncore"
    )

    doFirst {
        outputFile.get().asFile.parentFile.mkdirs()
    }
}

// Linux: the same one-runtime core as Windows, as a c-shared .so. Without it YpTunCore.isAvailable
// is false, so DesktopEngineController reports isSupported=false and every engine falls back to the
// olcrtc subprocess - i.e. no sing-box/Xray/AmneziaWG/VK-TURN at all. Host arch only (CGo).
if (currentBuildOs.isLinux) {
    val buildYpTunCoreLinux = registerYpTunCoreBuildTask(
        taskName = "buildYpTunCoreLinux${hostDesktopArch.replaceFirstChar { it.uppercase() }}",
        goos = "linux",
        goarch = hostDesktopArch,
        outputName = "yptuncore-linux-$hostDesktopArch.so"
    )
    desktopNativeAssetTasks.add(buildYpTunCoreLinux)
    hostDesktopNativeAssetTasks.add(buildYpTunCoreLinux)

    val copyCronetLinux = registerCronetCopyTask("linux", hostDesktopArch, "libcronet.so")
    desktopNativeAssetTasks.add(copyCronetLinux)
    hostDesktopNativeAssetTasks.add(copyCronetLinux)

    val downloadTrustTunnelLinux = tasks.register<DownloadFileTask>("downloadTrustTunnelLinux") {
        sourceUrl.set(
            "https://github.com/TrustTunnel/TrustTunnelClient/releases/download/" +
                "v$trustTunnelVersion/trusttunnel_client-v$trustTunnelVersion-linux-$trustTunnelArch.tar.gz"
        )
        outputFile.set(
            layout.buildDirectory.file("tmp/trusttunnel/trusttunnel-linux-$trustTunnelArch-$trustTunnelVersion.tar.gz")
        )
    }

    val extractTrustTunnelClientLinux = tasks.register<ExtractTarGzEntryTask>("extractTrustTunnelClientLinux") {
        tarGzFile.set(downloadTrustTunnelLinux.flatMap { it.outputFile })
        entrySuffix.set("/trusttunnel_client")
        outputFile.set(generatedNativeResources.map { it.file("native/trusttunnel-client-linux-$hostDesktopArch") })
    }

    val extractTrustTunnelWizardLinux = tasks.register<ExtractTarGzEntryTask>("extractTrustTunnelWizardLinux") {
        tarGzFile.set(downloadTrustTunnelLinux.flatMap { it.outputFile })
        entrySuffix.set("/setup_wizard")
        outputFile.set(generatedNativeResources.map { it.file("native/trusttunnel-wizard-linux-$hostDesktopArch") })
    }

    desktopNativeAssetTasks.add(extractTrustTunnelClientLinux)
    desktopNativeAssetTasks.add(extractTrustTunnelWizardLinux)
    hostDesktopNativeAssetTasks.add(extractTrustTunnelClientLinux)
    hostDesktopNativeAssetTasks.add(extractTrustTunnelWizardLinux)
}

// Windows natives are built/downloaded for the HOST arch only: the cores are CGo (a c-shared .dll),
// so cross-building them needs a full cross C toolchain. amd64 comes off a normal runner, arm64 off a
// native windows-11-arm runner (see .github/workflows/windows-desktop.yml).
if (currentBuildOs.isWindows) {
    val buildYpTunCoreWindows = registerYpTunCoreBuildTask(
        taskName = "buildYpTunCoreWindows${hostDesktopArch.replaceFirstChar { it.uppercase() }}",
        goos = "windows",
        goarch = hostDesktopArch,
        outputName = "yptuncore-windows-$hostDesktopArch.dll"
    )
    desktopNativeAssetTasks.add(buildYpTunCoreWindows)
    hostDesktopNativeAssetTasks.add(buildYpTunCoreWindows)

    val copyCronetWindows = registerCronetCopyTask("windows", hostDesktopArch, "libcronet.dll")
    desktopNativeAssetTasks.add(copyCronetWindows)
    hostDesktopNativeAssetTasks.add(copyCronetWindows)

    val tun2SocksWindowsOutput = generatedNativeResources.map {
        it.file("native/tun2socks-windows-$hostDesktopArch.exe")
    }
    val wintunWindowsOutput = generatedNativeResources.map {
        it.file("native/wintun.dll")
    }

    val downloadTun2SocksWindows = tasks.register<DownloadFileTask>("downloadTun2SocksWindows") {
        sourceUrl.set("https://github.com/xjasonlyu/tun2socks/releases/download/v$tun2SocksVersion/tun2socks-windows-$hostDesktopArch.zip")
        outputFile.set(layout.buildDirectory.file("tmp/tun2socks/tun2socks-windows-$hostDesktopArch-$tun2SocksVersion.zip"))
    }

    val extractTun2SocksWindows = tasks.register<ExtractZipEntryTask>("extractTun2SocksWindows") {
        zipFile.set(downloadTun2SocksWindows.flatMap { it.outputFile })
        entrySuffix.set("tun2socks-windows-$hostDesktopArch.exe")
        outputFile.set(tun2SocksWindowsOutput)
    }

    val downloadWintunWindows = tasks.register<DownloadFileTask>("downloadWintunWindows") {
        sourceUrl.set("https://www.wintun.net/builds/wintun-$wintunVersion.zip")
        outputFile.set(layout.buildDirectory.file("tmp/wintun/wintun-$wintunVersion.zip"))
    }

    val extractWintunWindows = tasks.register<ExtractZipEntryTask>("extractWintunWindows") {
        zipFile.set(downloadWintunWindows.flatMap { it.outputFile })
        // The wintun archive ships one DLL per arch; pick the host's.
        entrySuffix.set("/bin/$hostDesktopArch/wintun.dll")
        outputFile.set(wintunWindowsOutput)
    }

    val downloadTrustTunnelWindows = tasks.register<DownloadFileTask>("downloadTrustTunnelWindows") {
        sourceUrl.set(
            "https://github.com/TrustTunnel/TrustTunnelClient/releases/download/" +
                "v$trustTunnelVersion/trusttunnel_client-v$trustTunnelVersion-windows-$trustTunnelArch.zip"
        )
        outputFile.set(
            layout.buildDirectory.file("tmp/trusttunnel/trusttunnel-windows-$trustTunnelArch-$trustTunnelVersion.zip")
        )
    }

    val extractTrustTunnelClientWindows = tasks.register<ExtractZipEntryTask>("extractTrustTunnelClientWindows") {
        zipFile.set(downloadTrustTunnelWindows.flatMap { it.outputFile })
        // The Windows archive is flat, unlike the Linux tarball which nests everything one level deep.
        entrySuffix.set("trusttunnel_client.exe")
        outputFile.set(
            generatedNativeResources.map { it.file("native/trusttunnel-client-windows-$hostDesktopArch.exe") }
        )
    }

    val extractTrustTunnelWizardWindows = tasks.register<ExtractZipEntryTask>("extractTrustTunnelWizardWindows") {
        zipFile.set(downloadTrustTunnelWindows.flatMap { it.outputFile })
        entrySuffix.set("setup_wizard.exe")
        outputFile.set(
            generatedNativeResources.map { it.file("native/trusttunnel-wizard-windows-$hostDesktopArch.exe") }
        )
    }

    desktopNativeAssetTasks.add(extractTun2SocksWindows)
    desktopNativeAssetTasks.add(extractWintunWindows)
    desktopNativeAssetTasks.add(extractTrustTunnelClientWindows)
    desktopNativeAssetTasks.add(extractTrustTunnelWizardWindows)
    hostDesktopNativeAssetTasks.add(extractTun2SocksWindows)
    hostDesktopNativeAssetTasks.add(extractWintunWindows)
    hostDesktopNativeAssetTasks.add(extractTrustTunnelClientWindows)
    hostDesktopNativeAssetTasks.add(extractTrustTunnelWizardWindows)

    if (hostDesktopArch == "amd64") {
        val winDivertVersion = "2.2.2"
        val winDivertIncludeDir = layout.buildDirectory.dir("tmp/windivert/include")
        val downloadWinDivertWindows = tasks.register<DownloadFileTask>("downloadWinDivertWindows") {
            sourceUrl.set("https://github.com/basil00/WinDivert/releases/download/v$winDivertVersion/WinDivert-$winDivertVersion-A.zip")
            outputFile.set(layout.buildDirectory.file("tmp/windivert/WinDivert-$winDivertVersion-A.zip"))
        }
        val extractWinDivertDllWindows = tasks.register<ExtractZipEntryTask>("extractWinDivertDllWindows") {
            zipFile.set(downloadWinDivertWindows.flatMap { it.outputFile })
            entrySuffix.set("/x64/WinDivert.dll")
            outputFile.set(generatedNativeResources.map { it.file("native/WinDivert.dll") })
        }
        val extractWinDivertSysWindows = tasks.register<ExtractZipEntryTask>("extractWinDivertSysWindows") {
            zipFile.set(downloadWinDivertWindows.flatMap { it.outputFile })
            entrySuffix.set("/x64/WinDivert64.sys")
            outputFile.set(generatedNativeResources.map { it.file("native/WinDivert64.sys") })
        }
        val extractWinDivertHeaderWindows = tasks.register<ExtractZipEntryTask>("extractWinDivertHeaderWindows") {
            zipFile.set(downloadWinDivertWindows.flatMap { it.outputFile })
            entrySuffix.set("/include/windivert.h")
            outputFile.set(winDivertIncludeDir.map { it.file("windivert.h") })
        }
        val zapretRootCommonDir = rootProject.layout.projectDirectory.dir("androidApp/src/main/jni/zapret_root")
        val zapretRootWinSrc = layout.projectDirectory.file("src/main/native/zapret_root/zapret_root_win.c")
        val winCCompiler = providers.environmentVariable("CC").orElse("gcc")
        val buildZapretRootWindows = tasks.register<Exec>("buildZapretRootWindows") {
            dependsOn(extractWinDivertHeaderWindows)
            val outExe = generatedNativeResources.map { it.file("native/zapret-root-windows-amd64.exe") }
            val commonDir = zapretRootCommonDir.asFile
            val incDir = winDivertIncludeDir.get().asFile
            inputs.files(
                zapretRootWinSrc,
                commonDir.resolve("zapret_dpi_common.h"),
                incDir.resolve("windivert.h"),
            )
            outputs.file(outExe)
            doFirst { outExe.get().asFile.parentFile.mkdirs() }
            commandLine(
                winCCompiler.get(),
                "-O2",
                "-s",
                "-I", commonDir.absolutePath,
                "-I", incDir.absolutePath,
                zapretRootWinSrc.asFile.absolutePath,
                "-lws2_32",
                "-o", outExe.get().asFile.absolutePath,
            )
        }
        desktopNativeAssetTasks.add(extractWinDivertDllWindows)
        desktopNativeAssetTasks.add(extractWinDivertSysWindows)
        desktopNativeAssetTasks.add(buildZapretRootWindows)
        hostDesktopNativeAssetTasks.add(extractWinDivertDllWindows)
        hostDesktopNativeAssetTasks.add(extractWinDivertSysWindows)
        hostDesktopNativeAssetTasks.add(buildZapretRootWindows)
    }
}

fun requiredHostNativeResourcePaths(): List<String> = buildList {
    add("olcrtc-data/names")
    add("olcrtc-data/surnames")
    when {
        currentBuildOs.isMacOsX -> {
            add("native/olcrtc-darwin-$hostDesktopArch")
            add("native/libolcrtc-darwin-$hostDesktopArch.dylib")
            add("native/mieru-darwin-$hostDesktopArch")
        }
        currentBuildOs.isWindows -> {
            add("native/olcrtc-windows-$hostDesktopArch.exe")
            add("native/olcrtc-windows-$hostDesktopArch.dll")
            add("native/tun2socks-windows-$hostDesktopArch.exe")
            add("native/wintun.dll")
            add("native/yptuncore-windows-$hostDesktopArch.dll")
            add("native/trusttunnel-client-windows-$hostDesktopArch.exe")
            add("native/trusttunnel-wizard-windows-$hostDesktopArch.exe")
            add("native/openflux-windows-$hostDesktopArch.exe")
            add("native/mieru-windows-$hostDesktopArch.exe")
            if (hostDesktopArch == "amd64") {
                add("native/zapret-root-windows-amd64.exe")
                add("native/WinDivert.dll")
                add("native/WinDivert64.sys")
            }
            snolcHostName?.let { add("native/$it") }
            csqttHostNames.forEach { add("native/$it") }
        }
        currentBuildOs.isLinux -> {
            add("native/openflux-linux-$hostDesktopArch")
            add("native/mieru-linux-$hostDesktopArch")
            add("native/zapret-root-linux-$hostDesktopArch")
            snolcHostName?.let { add("native/$it") }
            csqttHostNames.forEach { add("native/$it") }
            add("native/olcrtc-linux-$hostDesktopArch")
            add("native/libolcrtc-linux-$hostDesktopArch.so")
            add("native/hev-socks5-tunnel-linux-$hostDesktopArch")
            add("native/yptuncore-linux-$hostDesktopArch.so")
            add("native/trusttunnel-client-linux-$hostDesktopArch")
            add("native/trusttunnel-wizard-linux-$hostDesktopArch")
        }
    }
}

val verifyDesktopNativeResources = tasks.register<VerifyNativeResourcesTask>("verifyDesktopNativeResources") {
    dependsOn(hostDesktopNativeAssetTasks.toList())
    resourcesDir.set(generatedNativeResources)
    requiredPaths.set(requiredHostNativeResourcePaths())
}

tasks.register("buildDesktopNativeAssets") {
    dependsOn(desktopNativeAssetTasks)
    dependsOn(verifyDesktopNativeResources)
}

sourceSets {
    main {
        resources.srcDir(generatedNativeResources)
        resources.srcDir(layout.projectDirectory.dir("appIcons"))
        // The VPS auto-installers upload these to the server over SSH — the very same gzip'd server
        // binaries the APK ships in assets/, taken from there instead of a second copy in git.
        resources.srcDir(rootProject.layout.projectDirectory.dir("androidApp/src/main/assets"))
        // Zygisk module: Android-only, nothing on a PC can use it.
        resources.exclude("olcvpnhide.zip")
        when {
            currentBuildOs.isWindows -> {
                resources.exclude("native/*-linux-*", "native/*-darwin-*", "native/libcronet.so", "native/*.so", "native/*.h")
                if (hostDesktopArch == "amd64") {
                    resources.exclude("native/*-arm64*", "native/*-arm.*", "native/wintun-arm64.dll")
                } else if (hostDesktopArch == "arm64") {
                    resources.exclude("native/*-amd64*", "native/*-x64*")
                }
            }
            currentBuildOs.isLinux -> {
                resources.exclude("native/*-windows-*", "native/*-darwin-*", "native/*.dll", "native/*.exe", "native/*.sys", "native/*.h")
                if (hostDesktopArch == "amd64") {
                    resources.exclude("native/*-arm64*", "native/*-arm.*")
                } else if (hostDesktopArch == "arm64") {
                    resources.exclude("native/*-amd64*", "native/*-x64*")
                }
            }
        }
    }
}

if (currentBuildOs.isWindows) {
    val jpackageAppRootDir = layout.buildDirectory.dir("compose/binaries/main-release/app")

    tasks.register<Zip>("packageReleasePortableZip") {
        group = "distribution"
        description = "Packages a portable Windows zip from the jpackage app image."

        dependsOn("createReleaseDistributable")
        from(jpackageAppRootDir)
        archiveFileName.set("$desktopPackageName-$desktopPackageVersion-windows-$hostDesktopArch-portable.zip")
        destinationDirectory.set(layout.buildDirectory.dir("compose/binaries/main-release/portable"))

        doFirst {
            val appRoot = jpackageAppRootDir.get().asFile
            val appEntries = appRoot.listFiles().orEmpty()
            require(appRoot.isDirectory && appEntries.isNotEmpty()) {
                "Windows portable app image was not created at ${appRoot.absolutePath}"
            }
        }
    }

    /**
     * The portable the user actually asked for: ONE .exe, no folder, no re-unpacking on every start.
     * A native launcher carries the app image appended to itself and unpacks it once into
     * %LOCALAPPDATA%\YPtun\portable\<version> — see packaging/windows/build-portable.ps1.
     */
    tasks.register<Exec>("packageReleasePortableExe") {
        group = "distribution"
        description = "Packages the single-file portable Windows .exe from the jpackage app image."

        dependsOn("createReleaseDistributable")
        val script = layout.projectDirectory.file("packaging/windows/build-portable.ps1")
        val appDir = jpackageAppRootDir.map { it.dir("YPtun") }
        val outDir = layout.buildDirectory.dir("compose/binaries/main-release/portable")
        commandLine(
            "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
            "-File", script.asFile.absolutePath,
            "-Version", desktopPackageVersion,
            "-AppDir", appDir.get().asFile.absolutePath,
            "-OutDir", outDir.get().asFile.absolutePath,
            "-Arch", hostDesktopArch,
        )
    }
}

tasks.named("processResources") {
    dependsOn(verifyDesktopNativeResources)
}

listOf(
    "run",
    "createReleaseDistributable",
    "packageReleaseDistributionForCurrentOS",
    "packageReleaseExe",
    "packageReleaseMsi",
    "packageReleaseDmg",
    "packageReleaseAppImage",
    "packageReleasePortableZip",
    "packageReleasePortableExe",
    "packageDeb",
    "packageReleaseDeb"
).forEach { taskName ->
    tasks.matching { it.name == taskName }.configureEach {
        dependsOn(verifyDesktopNativeResources)
    }
}

compose.desktop {
    application {
        mainClass = "MainKt"

        // Without an explicit cap the JVM sizes its heap at 1/4 of physical RAM (2 GB on an 8 GB box,
        // 4 GB on a 16 GB one) and simply never collects until it gets there — which is what the
        // "YPtun eats 3 GB" reports actually were. The app's live set is a Compose window plus a
        // bounded log buffer, so 512 MB is generous; the cap makes the GC keep the footprint honest.
        // MaxMetaspaceSize bounds the other half (Compose/Kotlin generate a lot of classes).
        jvmArgs += listOf(
            "--add-opens=java.base/java.io=ALL-UNNAMED",
            "--add-opens=java.base/java.net=ALL-UNNAMED",
            "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
            "-Xmx512m",
            "-XX:MaxMetaspaceSize=256m",
            // Hand freed pages back to the OS instead of holding the high-water mark forever, so the
            // number the user sees in Task Manager falls again after a burst.
            "-XX:+UseG1GC",
            "-XX:G1PeriodicGCInterval=30000",
            "-XX:MinHeapFreeRatio=10",
            "-XX:MaxHeapFreeRatio=25",
            // issue #54: on a PC where Java Access Bridge was ever switched on (jabswitch, some screen
            // readers write ~/.accessibility.properties with assistive_technologies=...AccessBridge) AWT
            // tries to load that class at the first Swing call. Our trimmed runtime has no jdk.accessibility
            // module, so the app died with "AWTError: Assistive Technology not found" before any window.
            // A non-null (empty) property wins over those files, so nothing is looked up at all.
            "-Djavax.accessibility.assistive_technologies=",
        )

        buildTypes.release.proguard {
            isEnabled.set(false)
        }

        nativeDistributions {
            modules("jdk.httpserver", "java.net.http")
            targetFormats(*currentBuildTargetFormats)
            packageName = desktopPackageName
            packageVersion = desktopPackageVersion

            linux {
                iconFile.set(project.file("appIcons/LinuxIcon.png"))
                // packageName is deliberately NOT overridden: it would also rename the jpackage app
                // image directory and break prepareReleaseLinuxAppDir. jpackage already lowercases the
                // app name for the .deb package name ("YPtun" -> "yptun"), which is what dpkg requires.
                debMaintainer = "yptun@users.noreply.github.com"
                appCategory = "net"
                menuGroup = "Network"
                appRelease = "1"
                shortcut = true
            }
            windows {
                iconFile.set(project.file("appIcons/WindowsIcon.ico"))
                menuGroup = "YPtun"
                shortcut = true
                dirChooser = true
                upgradeUuid = "6f0aaf78-dbed-4745-9d95-9e63f10a30de"
            }
            macOS {
                iconFile.set(project.file("appIcons/MacosIcon.icns"))
                bundleID = "org.olcbox.app.desktopApp"
            }
        }
    }
}

if (currentBuildOs.isLinux) {
    val appImageTool = providers.environmentVariable("APPIMAGETOOL").orElse("appimagetool")
    val jpackageAppDir = layout.buildDirectory.dir("compose/binaries/main-release/app/$desktopPackageName")
    val appDir = layout.buildDirectory.dir("compose/binaries/main-release/appimage/AppDir")
    val linuxIconFile = layout.projectDirectory.file("appIcons/LinuxIcon.png")
    val appImageFile = layout.buildDirectory.file(
        "compose/binaries/main-release/appimage/$desktopPackageName-$desktopPackageVersion-$hostDesktopArch.AppImage"
    )
    val linuxUrlSchemes = listOf("yptun", "vless", "vmess", "ss", "trojan", "hysteria2", "tuic")
        .joinToString("") { "x-scheme-handler/$it;" }

    // jpackage's maintainer scripts run `xdg-desktop-menu` under `set -e`; it exits 3 wherever there is
    // no XDG menu directory (sway, i3, minimal installs) and dpkg leaves the package half-configured.
    // Its .desktop also registers no URL schemes, so yptun://, vless://… links never reached the .deb
    // build (only the AppImage had them). Rewrite both in the finished package.
    val fixReleaseDeb = tasks.register<Exec>("fixReleaseDeb") {
        group = "distribution"
        description = "Makes the .deb's menu registration non-fatal and registers the URL schemes."
        commandLine(
            "sh",
            "-c",
            """
            set -eu
            deb=${'$'}(ls "${'$'}1"/*.deb | head -1)
            work=${'$'}(mktemp -d)
            dpkg-deb -R "${'$'}deb" "${'$'}work"
            for s in postinst prerm postrm; do
              f="${'$'}work/DEBIAN/${'$'}s"
              if [ -f "${'$'}f" ]; then sed -i '/^xdg-desktop-menu /{/|| true${'$'}/!s/${'$'}/ || true/}' "${'$'}f"; fi
            done
            if [ -f "${'$'}work/DEBIAN/control" ] && grep -q 'libjpeg62-turbo' "${'$'}work/DEBIAN/control"; then
              sed -i -E 's/\blibjpeg62-turbo([[:space:]]*\([^)]*\))?([[:space:]]*\|[^,]*)?/libjpeg62-turbo\1 | libjpeg62 | libjpeg-turbo8/g' "${'$'}work/DEBIAN/control"
            fi
            for d in "${'$'}work"/opt/*/lib/*.desktop; do
              sed -i -e 's|^\(Exec=[^ ]*\).*${'$'}|\1 %u|' -e "s|^MimeType=.*${'$'}|MimeType=${'$'}2|" "${'$'}d"
            done
            dpkg-deb --root-owner-group --build "${'$'}work" "${'$'}deb" >/dev/null
            rm -rf "${'$'}work"
            echo "fixed ${'$'}deb"
            """.trimIndent(),
            "fixReleaseDeb",
            layout.buildDirectory.dir("compose/binaries/main-release/deb").get().asFile.absolutePath,
            linuxUrlSchemes
        )
    }
    tasks.matching { it.name == "packageReleaseDeb" }.configureEach { finalizedBy(fixReleaseDeb) }

    val prepareReleaseLinuxAppDir = tasks.register<Exec>("prepareReleaseLinuxAppDir") {
        group = "distribution"
        description = "Prepares the AppDir layout used by appimagetool."

        dependsOn("packageReleaseAppImage")
        inputs.dir(jpackageAppDir)
        inputs.file(linuxIconFile)
        outputs.dir(appDir)

        commandLine(
            "sh",
            "-c",
            """
            set -eu

            source_dir="${'$'}1"
            target_dir="${'$'}2"
            icon_file="${'$'}3"

            rm -rf "${'$'}target_dir"
            mkdir -p "${'$'}target_dir"
            cp -R "${'$'}source_dir/." "${'$'}target_dir/"

            cat > "${'$'}target_dir/AppRun" <<'APPRUN'
            #!/bin/sh
            HERE="${'$'}(dirname "${'$'}(readlink -f "${'$'}0")")"
            export JAVA_HOME="${'$'}HERE/lib/runtime"
            export PATH="${'$'}HERE/bin:${'$'}HERE/lib/runtime/bin:${'$'}PATH"
            exec "${'$'}HERE/bin/$desktopPackageName" "${'$'}@"
            APPRUN
            chmod +x "${'$'}target_dir/AppRun"

            if [ -f "${'$'}target_dir/lib/runtime/bin/java" ]; then
                ln -sf ../lib/runtime/bin/java "${'$'}target_dir/bin/java"
            fi

            cat > "${'$'}target_dir/org.olcbox.app.desktopApp.desktop" <<'DESKTOP'
            [Desktop Entry]
            Type=Application
            Name=$desktopPackageName
            Comment=Fast, versatile VPN client to bypass censorship
            Exec=$desktopPackageName %u
            Icon=olcbox
            Categories=Network;Utility;
            Terminal=false
            MimeType=$linuxUrlSchemes
            DESKTOP

            cp "${'$'}icon_file" "${'$'}target_dir/olcbox.png"
            """.trimIndent(),
            "prepareReleaseLinuxAppDir",
            jpackageAppDir.get().asFile.absolutePath,
            appDir.get().asFile.absolutePath,
            linuxIconFile.asFile.absolutePath
        )
    }

    val packageReleaseLinuxAppImage = tasks.register<Exec>("packageReleaseLinuxAppImage") {
        group = "distribution"
        description = "Packages the Linux desktop app as a real .AppImage file."

        dependsOn(prepareReleaseLinuxAppDir)
        inputs.dir(appDir)
        outputs.file(appImageFile)

        commandLine(
            appImageTool.get(),
            appDir.get().asFile.absolutePath,
            appImageFile.get().asFile.absolutePath
        )
    }

    tasks.matching { it.name == "packageReleaseDistributionForCurrentOS" }.configureEach {
        dependsOn(packageReleaseLinuxAppImage)
    }
}



/**
 * Desktop only: hold the whole Compose train at the version the catalog declares.
 *
 * ComposeNativeTray requires Compose 1.12.0 stable, so conflict resolution lifted every
 * org.jetbrains.compose module from 1.12.0-alpha01 up to 1.12.0 — every module except material3,
 * which JetBrains never released as stable (M3 expressive ships as alphas only). The result was
 * foundation 1.12.0, where `CustomStyle.applyStyle` takes a `CustomStyleScope`, running material3
 * 1.12.0-alpha01, compiled when that parameter was still a `StyleScope`: every screen holding a
 * text field died with an AbstractMethodError out of OutlinedTextFieldDefaults. Moving material3
 * forward instead is not an option — alpha02/alpha03 pin runtime to versions androidx never
 * published. Android never pulls the tray in, so it was already on this train and is untouched.
 */
private fun org.gradle.api.artifacts.Configuration.pinComposeToCatalogVersion(version: String) {
    resolutionStrategy.eachDependency {
        // Only the drifting train, not material-icons-extended, which is frozen at 1.7.3.
        if (requested.group.startsWith("org.jetbrains.compose") &&
            requested.version.orEmpty().startsWith(version.substringBefore('-'))
        ) {
            useVersion(version)
            because("material3 has no 1.12.0 release; a mixed train breaks OutlinedTextField")
        }
    }
}

configurations.configureEach { pinComposeToCatalogVersion(libs.versions.compose.multiplatform.get()) }
