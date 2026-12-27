package org.olcbox.app.vpn.adblock

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * In-process local SOCKS5 proxy used by `Максимальный+` (`AdBlockLevel.MaxPlus`) in front of the
 * core SOCKS5 inbound (`tun2socks` -> `AdMitmProxy` -> `coreSocksPort`).
 *
 * Capabilities (without root):
 * - Extracts TLS ClientHello SNI and performs local CA TLS termination for eligible HTTPS traffic.
 * - Filters ad/tracking/telemetry URLs and paths even on first-party domains (`204 No Content`).
 * - Injects lightweight CSS cosmetic ad-hiding rules into `text/html` pages.
 * - Automatically remembers and bypasses hosts whose clients reject the user CA (cert pinning).
 * - Transparently relays non-HTTP/HTTPS, UDP ASSOCIATE, WebSockets, and exempted banking/auth hosts.
 */
class AdMitmProxy(
    private val upstreamSocksPort: Int,
    private val caStore: AdBlockCaStore,
    private val upstreamUsername: String = "",
    private val upstreamPassword: String = "",
    private val upstreamSslFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val log: (String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val autoBypassedHosts = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    var listenPort: Int = 0
        private set

    fun start(): Int {
        if (running.get()) return listenPort
        caStore.ensureCa()
        val ss = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        listenPort = ss.localPort
        running.set(true)
        val pool = Executors.newCachedThreadPool { r ->
            Thread(r, "yptun-ad-mitm").apply { isDaemon = true }
        }
        executor = pool
        Thread({
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                } catch (_: IOException) {
                    if (!running.get()) break
                }
            }
        }, "yptun-ad-mitm-accept").apply {
            isDaemon = true
            start()
        }
        log("AdMitmProxy started on 127.0.0.1:$listenPort -> 127.0.0.1:$upstreamSocksPort")
        return listenPort
    }

    fun stop() {
        running.set(false)
        listenPort = 0
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
    }

    private fun handleClient(client: Socket) {
        var upstream: Socket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = CONNECT_TIMEOUT_MS
            val clientIn = client.getInputStream()
            val clientOut = client.getOutputStream()

            // 1. Read SOCKS5 greeting from tun2socks.
            val ver = clientIn.read()
            if (ver != 0x05) {
                client.close()
                return
            }
            val nMethods = clientIn.read()
            if (nMethods <= 0) {
                client.close()
                return
            }
            val methods = ByteArray(nMethods)
            readFully(clientIn, methods)
            clientOut.write(byteArrayOf(0x05, 0x00))
            clientOut.flush()

            // 2. Read SOCKS5 request header.
            val reqHead = ByteArray(4)
            readFully(clientIn, reqHead)
            if (reqHead[0].toInt() != 0x05) {
                client.close()
                return
            }
            val cmd = reqHead[1].toInt() and 0xFF
            val atyp = reqHead[3].toInt() and 0xFF
            val addrRaw: ByteArray
            val targetHost: String
            when (atyp) {
                0x01 -> {
                    addrRaw = ByteArray(4)
                    readFully(clientIn, addrRaw)
                    targetHost = InetAddress.getByAddress(addrRaw).hostAddress.orEmpty()
                }
                0x03 -> {
                    val len = clientIn.read()
                    if (len <= 0) {
                        client.close()
                        return
                    }
                    val domainBytes = ByteArray(len)
                    readFully(clientIn, domainBytes)
                    addrRaw = byteArrayOf(len.toByte()) + domainBytes
                    targetHost = String(domainBytes, StandardCharsets.US_ASCII)
                }
                0x04 -> {
                    addrRaw = ByteArray(16)
                    readFully(clientIn, addrRaw)
                    targetHost = InetAddress.getByAddress(addrRaw).hostAddress.orEmpty()
                }
                else -> {
                    client.close()
                    return
                }
            }
            val portBytes = ByteArray(2)
            readFully(clientIn, portBytes)
            val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

            // 3. Connect to upstream SOCKS5 (sing-box / xray / core).
            upstream = Socket().apply {
                tcpNoDelay = true
                connect(InetSocketAddress("127.0.0.1", upstreamSocksPort), CONNECT_TIMEOUT_MS)
                soTimeout = CONNECT_TIMEOUT_MS
            }
            val upIn = upstream.getInputStream()
            val upOut = upstream.getOutputStream()

            val useUpAuth = upstreamUsername.isNotEmpty() || upstreamPassword.isNotEmpty()
            if (useUpAuth) {
                upOut.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
            } else {
                upOut.write(byteArrayOf(0x05, 0x01, 0x00))
            }
            upOut.flush()
            val upGreeting = ByteArray(2)
            readFully(upIn, upGreeting)
            if (upGreeting[0].toInt() != 0x05) {
                client.close()
                upstream.close()
                return
            }
            when (upGreeting[1].toInt() and 0xFF) {
                0x00 -> Unit
                0x02 if useUpAuth -> {
                    val uBytes = upstreamUsername.toByteArray(StandardCharsets.UTF_8)
                    val pBytes = upstreamPassword.toByteArray(StandardCharsets.UTF_8)
                    val authPacket = ByteArrayOutputStream().apply {
                        write(0x01)
                        write(uBytes.size)
                        write(uBytes)
                        write(pBytes.size)
                        write(pBytes)
                    }.toByteArray()
                    upOut.write(authPacket)
                    upOut.flush()
                    val authReply = ByteArray(2)
                    readFully(upIn, authReply)
                    if (authReply[1].toInt() != 0x00) {
                        client.close()
                        upstream.close()
                        return
                    }
                }
                else -> {
                    client.close()
                    upstream.close()
                    return
                }
            }

            // Forward exact SOCKS5 request to upstream.
            val reqPacket = ByteArrayOutputStream().apply {
                write(reqHead)
                write(addrRaw)
                write(portBytes)
            }.toByteArray()
            upOut.write(reqPacket)
            upOut.flush()

            // Read upstream SOCKS5 reply and forward it to client.
            val repHead = ByteArray(4)
            readFully(upIn, repHead)
            val repAddrLen = when (repHead[3].toInt() and 0xFF) {
                0x01 -> 4
                0x04 -> 16
                0x03 -> (upIn.read().also { if (it < 0) throw EOFException() })
                else -> throw IOException("Unsupported SOCKS5 reply ATYP")
            }
            val repRest = ByteArray(repAddrLen + 2)
            readFully(upIn, repRest)
            val repPacket = ByteArrayOutputStream().apply {
                write(repHead)
                if ((repHead[3].toInt() and 0xFF) == 0x03) write(repAddrLen)
                write(repRest)
            }.toByteArray()
            clientOut.write(repPacket)
            clientOut.flush()

            if (repHead[1].toInt() != 0x00 || cmd != 0x01) {
                // Non-CONNECT (e.g. UDP ASSOCIATE) or failed connect: keep control socket open without idle timeout.
                client.soTimeout = 0
                upstream.soTimeout = 0
                splice(clientIn, clientOut, upIn, upOut, client, upstream)
                return
            }

            client.soTimeout = IDLE_TIMEOUT_MS
            upstream.soTimeout = IDLE_TIMEOUT_MS

            when (targetPort) {
                80 -> handlePlainHttp(clientIn, clientOut, upIn, upOut, targetHost)
                443 -> handleHttpsOrBypass(client, clientIn, clientOut, upstream, upIn, upOut, targetHost)
                else -> splice(clientIn, clientOut, upIn, upOut, client, upstream)
            }
        } catch (_: Throwable) {
            // Connection closed or reset.
        } finally {
            runCatching { client.close() }
            runCatching { upstream?.close() }
        }
    }

    private fun handleHttpsOrBypass(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        upstream: Socket,
        upIn: InputStream,
        upOut: OutputStream,
        socksHost: String,
    ) {
        val peekBuf = ByteArray(5)
        val firstRead = readAtMost(clientIn, peekBuf, 5)
        if (firstRead < 5 || peekBuf[0] != 0x16.toByte()) {
            if (firstRead > 0) {
                upOut.write(peekBuf, 0, firstRead)
                upOut.flush()
            }
            splice(clientIn, clientOut, upIn, upOut, client, upstream)
            return
        }
        val recordLen = ((peekBuf[3].toInt() and 0xFF) shl 8) or (peekBuf[4].toInt() and 0xFF)
        if (recordLen <= 0 || recordLen > 16000) {
            upOut.write(peekBuf, 0, firstRead)
            upOut.flush()
            splice(clientIn, clientOut, upIn, upOut, client, upstream)
            return
        }
        val bodyBuf = ByteArray(recordLen)
        val bodyRead = readAtMost(clientIn, bodyBuf, recordLen)
        val fullRecord = ByteArray(firstRead + bodyRead).apply {
            System.arraycopy(peekBuf, 0, this, 0, firstRead)
            if (bodyRead > 0) System.arraycopy(bodyBuf, 0, this, firstRead, bodyRead)
        }

        val sni = parseTlsSni(fullRecord) ?: socksHost.takeIf { it.isNotBlank() && !isIpLiteral(it) }
        if (sni.isNullOrBlank() || shouldBypassHost(sni)) {
            upOut.write(fullRecord)
            upOut.flush()
            splice(clientIn, clientOut, upIn, upOut, client, upstream)
            return
        }

        val clientInput = PrefixInputStream(fullRecord, clientIn)
        val clientWrapped = DelegatedInputSocket(client, clientInput)
        val clientSsl = try {
            val ctx = caStore.sslContextForHost(sni)
            (ctx.socketFactory.createSocket(clientWrapped, sni, 443, true) as SSLSocket).apply {
                useClientMode = false
                runCatching {
                    sslParameters = sslParameters.apply {
                        applicationProtocols = arrayOf("http/1.1")
                    }
                }
                soTimeout = IDLE_TIMEOUT_MS
            }
        } catch (t: Throwable) {
            log("MITM clientSsl setup failed for $sni: ${t.javaClass.simpleName}: ${t.message}")
            autoBypassedHosts.add(sni.lowercase())
            upOut.write(fullRecord)
            upOut.flush()
            splice(clientIn, clientOut, upIn, upOut, client, upstream)
            return
        }

        try {
            clientSsl.startHandshake()
        } catch (t: Throwable) {
            // Client rejected local CA (certificate pinning or strict trust store).
            log("MITM client handshake failed for $sni (auto-bypassing): ${t.javaClass.simpleName}: ${t.message}")
            autoBypassedHosts.add(sni.lowercase())
            runCatching { clientSsl.close() }
            runCatching { upstream.close() }
            return
        }

        val upstreamSsl = try {
            (upstreamSslFactory.createSocket(upstream, sni, 443, true) as SSLSocket).apply {
                useClientMode = true
                sslParameters = sslParameters.apply {
                    serverNames = listOf(javax.net.ssl.SNIHostName(sni))
                    runCatching { applicationProtocols = arrayOf("http/1.1") }
                }
                soTimeout = IDLE_TIMEOUT_MS
                startHandshake()
            }
        } catch (t: Throwable) {
            log("MITM upstream handshake failed for $sni (auto-bypassing): ${t.javaClass.simpleName}: ${t.message}")
            autoBypassedHosts.add(sni.lowercase())
            runCatching { clientSsl.close() }
            runCatching { upstream.close() }
            return
        }

        try {
            log("MITM ok: $sni")
            handlePlainHttp(
                clientIn = clientSsl.inputStream,
                clientOut = clientSsl.outputStream,
                upIn = upstreamSsl.inputStream,
                upOut = upstreamSsl.outputStream,
                defaultHost = sni,
            )
        } catch (t: Throwable) {
            log("MITM http error for $sni: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { clientSsl.close() }
            runCatching { upstreamSsl.close() }
        }
    }

    private fun handlePlainHttp(
        clientIn: InputStream,
        clientOut: OutputStream,
        upIn: InputStream,
        upOut: OutputStream,
        defaultHost: String,
    ) {
        val cIn = PushbackInputStream(clientIn, 8192)
        val uIn = PushbackInputStream(upIn, 8192)

        while (true) {
            val reqHead = readHttpHeaderBlock(cIn) ?: return
            val reqText = String(reqHead, StandardCharsets.ISO_8859_1)
            val lines = reqText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val parts = requestLine.split(' ')
            if (parts.size < 3) return
            val method = parts[0]
            val path = parts[1]
            val headers = parseHeaders(lines.drop(1))
            val host = headers["host"]?.substringBefore(':')?.lowercase() ?: defaultHost.lowercase()

            if (isBlockedHttpRequest(host, path)) {
                // Consume request body if any before sending 204.
                val reqLen = headers["content-length"]?.toLongOrNull() ?: 0L
                if (reqLen > 0) skipBytes(cIn, reqLen)
                val response = "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                clientOut.write(response.toByteArray(StandardCharsets.ISO_8859_1))
                clientOut.flush()
                return
            }

            // Rewrite Accept-Encoding for HTML/navigation requests so we can inspect/inject CSS cleanly.
            val wantsHtml = headers["accept"]?.contains("text/html", ignoreCase = true) == true
            val isUpgrade = headers["upgrade"] != null || headers["connection"]?.contains("upgrade", true) == true
            val outHeadBytes = if (wantsHtml && !isUpgrade) {
                rewriteHeader(reqText, "Accept-Encoding", "gzip, identity").toByteArray(StandardCharsets.ISO_8859_1)
            } else {
                reqHead
            }

            upOut.write(outHeadBytes)
            forwardRequestBodyIfAny(cIn, upOut, headers)
            upOut.flush()

            if (isUpgrade) {
                splice(cIn, clientOut, uIn, upOut)
                return
            }

            // Read HTTP response headers.
            val respHead = readHttpHeaderBlock(uIn) ?: return
            val respText = String(respHead, StandardCharsets.ISO_8859_1)
            val respLines = respText.split("\r\n")
            val statusCode = respLines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 200
            val respHeaders = parseHeaders(respLines.drop(1))

            if (statusCode == 101) {
                clientOut.write(respHead)
                clientOut.flush()
                splice(cIn, clientOut, uIn, upOut)
                return
            }

            val contentType = respHeaders["content-type"].orEmpty().lowercase()
            val contentEncoding = respHeaders["content-encoding"].orEmpty().lowercase()
            val contentLength = respHeaders["content-length"]?.toLongOrNull()
            val isChunked = respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true

            val canInjectCosmetic = method != "HEAD" &&
                statusCode in 200..299 &&
                contentType.contains("text/html") &&
                (contentEncoding.isEmpty() || contentEncoding == "identity" || contentEncoding == "gzip") &&
                (isChunked || (contentLength != null && contentLength in 1..MAX_HTML_INJECT_BYTES))

            if (canInjectCosmetic) {
                val rawBody = readHttpBodyBytes(uIn, contentLength, isChunked, MAX_HTML_INJECT_BYTES)
                if (rawBody != null) {
                    val modified = runCatching {
                        RustAdblock.injectCosmeticHtml(rawBody, contentEncoding)
                    }.getOrNull() ?: run {
                        val plainBody = if (contentEncoding == "gzip") {
                            runCatching { GZIPInputStream(ByteArrayInputStream(rawBody)).readBytes() }.getOrNull()
                        } else {
                            rawBody
                        }
                        plainBody?.let { injectCosmeticCss(it) }
                    }
                    if (modified != null) {
                        val rewrittenHead = buildModifiedHtmlHeader(respLines, modified.size)
                        clientOut.write(rewrittenHead)
                        clientOut.write(modified)
                        clientOut.flush()
                        if (respHeaders["connection"]?.equals("close", true) == true) return
                        continue
                    }
                }
            }

            // Default: stream response headers + body untouched.
            clientOut.write(respHead)
            if (method != "HEAD" && statusCode != 204 && statusCode != 304) {
                when {
                    isChunked -> forwardChunkedBody(uIn, clientOut)
                    contentLength != null -> copyExactBytes(uIn, clientOut, contentLength)
                    else -> {
                        clientOut.flush()
                        copyUntilEof(uIn, clientOut)
                        return
                    }
                }
            }
            clientOut.flush()
            if (respHeaders["connection"]?.equals("close", ignoreCase = true) == true ||
                headers["connection"]?.equals("close", ignoreCase = true) == true
            ) {
                return
            }
        }
    }

    private fun shouldBypassHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (autoBypassedHosts.contains(h)) return true
        return runCatching { RustAdblock.isExemptHost(h) }
            .getOrElse { EXEMPT_SUFFIXES.any { suffix -> h == suffix || h.endsWith(".$suffix") } }
    }

    private fun isBlockedHttpRequest(host: String, path: String): Boolean {
        return runCatching { RustAdblock.shouldBlockUrl(host, path) }
            .getOrElse {
                val h = host.lowercase()
                val p = path.lowercase()
                BLOCKED_EXACT_HOSTS.any { h == it || h.endsWith(".$it") } ||
                    BLOCKED_URL_PATTERNS.any { pattern -> p.contains(pattern) }
            }
    }

    private fun injectCosmeticCss(htmlBytes: ByteArray): ByteArray {
        val html = String(htmlBytes, StandardCharsets.UTF_8)
        if (html.contains("yptun-adblock-cosmetic")) return htmlBytes
        val headClose = html.indexOf("</head>", ignoreCase = true)
        val injected = if (headClose >= 0) {
            buildString(html.length + COSMETIC_STYLE_TAG.length) {
                append(html, 0, headClose)
                append(COSMETIC_STYLE_TAG)
                append(html, headClose, html.length)
            }
        } else {
            COSMETIC_STYLE_TAG + html
        }
        return injected.toByteArray(StandardCharsets.UTF_8)
    }

    private fun buildModifiedHtmlHeader(respLines: List<String>, newLength: Int): ByteArray {
        val sb = StringBuilder()
        sb.append(respLines.firstOrNull().orEmpty()).append("\r\n")
        for (line in respLines.drop(1)) {
            if (line.isEmpty()) continue
            val name = line.substringBefore(':').trim().lowercase()
            if (name == "content-length" || name == "content-encoding" || name == "transfer-encoding") continue
            sb.append(line).append("\r\n")
        }
        sb.append("Content-Length: ").append(newLength).append("\r\n\r\n")
        return sb.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    private fun rewriteHeader(rawHead: String, targetName: String, newValue: String): String {
        val lines = rawHead.split("\r\n")
        val sb = StringBuilder()
        sb.append(lines.firstOrNull().orEmpty()).append("\r\n")
        var replaced = false
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            if (line.substringBefore(':').trim().equals(targetName, ignoreCase = true)) {
                sb.append(targetName).append(": ").append(newValue).append("\r\n")
                replaced = true
            } else {
                sb.append(line).append("\r\n")
            }
        }
        if (!replaced) sb.append(targetName).append(": ").append(newValue).append("\r\n")
        sb.append("\r\n")
        return sb.toString()
    }

    private fun forwardRequestBodyIfAny(
        cIn: InputStream,
        upOut: OutputStream,
        headers: Map<String, String>,
    ) {
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val len = headers["content-length"]?.toLongOrNull() ?: 0L
        when {
            isChunked -> forwardChunkedBody(cIn, upOut)
            len > 0 -> copyExactBytes(cIn, upOut, len)
        }
    }

    private fun readHttpHeaderBlock(input: InputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toByteArray()
            buf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> return buf.toByteArray()
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    private fun parseHeaders(lines: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in lines) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                map[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        return map
    }

    private fun readHttpBodyBytes(
        input: InputStream,
        contentLength: Long?,
        isChunked: Boolean,
        maxBytes: Long,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        if (isChunked) {
            while (true) {
                val sizeLine = readAsciiLine(input) ?: return null
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
                if (size == 0) {
                    // Consume trailing CRLF / trailers.
                    while (true) {
                        val trailer = readAsciiLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    return out.toByteArray()
                }
                if (out.size() + size > maxBytes) return null
                val chunk = ByteArray(size)
                readFully(input, chunk)
                out.write(chunk)
                readAsciiLine(input) // CRLF
            }
        } else if (contentLength != null) {
            if (contentLength > maxBytes) return null
            val buf = ByteArray(contentLength.toInt())
            readFully(input, buf)
            return buf
        }
        return null
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
        return null
    }

    private fun forwardChunkedBody(input: InputStream, output: OutputStream) {
        while (true) {
            val line = readAsciiLine(input) ?: return
            output.write("$line\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            val size = line.substringBefore(';').trim().toIntOrNull(16) ?: return
            if (size == 0) {
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    output.write("$trailer\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                    if (trailer.isEmpty()) break
                }
                output.flush()
                return
            }
            copyExactBytes(input, output, size.toLong())
            readAsciiLine(input)
            output.write("\r\n".toByteArray(StandardCharsets.ISO_8859_1))
        }
    }

    private fun copyExactBytes(input: InputStream, output: OutputStream, length: Long) {
        val buf = ByteArray(16384)
        var remaining = length
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) throw EOFException()
            output.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun copyUntilEof(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16384)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
        }
        output.flush()
    }

    private fun skipBytes(input: InputStream, length: Long) {
        val buf = ByteArray(8192)
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n <= 0) break
            remaining -= n
        }
    }

    private fun splice(
        cIn: InputStream,
        cOut: OutputStream,
        uIn: InputStream,
        uOut: OutputStream,
        clientSock: Socket? = null,
        upstreamSock: Socket? = null,
    ) {
        val pool = executor ?: return
        val upFuture = pool.submit {
            runCatching { copyUntilEof(cIn, uOut) }
            runCatching { upstreamSock?.shutdownOutput() }
        }
        runCatching { copyUntilEof(uIn, cOut) }
        runCatching { clientSock?.shutdownOutput() }
        runCatching { upFuture.get() }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) throw EOFException()
            off += n
        }
    }

    private fun readAtMost(input: InputStream, buf: ByteArray, max: Int): Int {
        var off = 0
        while (off < max) {
            val n = input.read(buf, off, max - off)
            if (n <= 0) break
            off += n
        }
        return off
    }

    private fun parseTlsSni(record: ByteArray): String? {
        return runCatching { RustAdblock.parseTlsSni(record) }.getOrElse { parseTlsSniFallback(record) }
    }

    private fun parseTlsSniFallback(record: ByteArray): String? {
        if (record.size < 43) return null
        if (record[0] != 0x16.toByte() || record[5] != 0x01.toByte()) return null
        var pos = 5 + 4 + 2 + 32 // record(5) + handshake(4) + version(2) + random(32)
        if (pos >= record.size) return null
        val sessionIdLen = record[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > record.size) return null
        val cipherLen = ((record[pos].toInt() and 0xFF) shl 8) or (record[pos + 1].toInt() and 0xFF)
        pos += 2 + cipherLen
        if (pos + 1 > record.size) return null
        val compLen = record[pos].toInt() and 0xFF
        pos += 1 + compLen
        if (pos + 2 > record.size) return null
        val extTotalLen = ((record[pos].toInt() and 0xFF) shl 8) or (record[pos + 1].toInt() and 0xFF)
        pos += 2
        val end = minOf(record.size, pos + extTotalLen)
        while (pos + 4 <= end) {
            val extType = ((record[pos].toInt() and 0xFF) shl 8) or (record[pos + 1].toInt() and 0xFF)
            val extLen = ((record[pos + 2].toInt() and 0xFF) shl 8) or (record[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + extLen > end) break
            if (extType == 0x0000 && extLen >= 5) {
                val nameType = record[pos + 2].toInt() and 0xFF
                val nameLen = ((record[pos + 3].toInt() and 0xFF) shl 8) or (record[pos + 4].toInt() and 0xFF)
                if (nameType == 0x00 && pos + 5 + nameLen <= end) {
                    return String(record, pos + 5, nameLen, StandardCharsets.US_ASCII)
                }
            }
            pos += extLen
        }
        return null
    }

    private fun isIpLiteral(host: String): Boolean {
        return runCatching { RustAdblock.isIpLiteral(host) }.getOrElse {
            if (host.contains(':')) return true
            val parts = host.split('.')
            parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
        }
    }

    private class PrefixInputStream(
        private val prefix: ByteArray,
        private val tail: InputStream,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int =
            if (pos < prefix.size) prefix[pos++].toInt() and 0xFF else tail.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos < prefix.size) {
                val count = minOf(len, prefix.size - pos)
                System.arraycopy(prefix, pos, b, off, count)
                pos += count
                return count
            }
            return tail.read(b, off, len)
        }

        override fun available(): Int = (prefix.size - pos) + tail.available()

        override fun close() = tail.close()
    }

    private class DelegatedInputSocket(
        private val delegate: Socket,
        private val customInput: InputStream,
    ) : Socket() {
        override fun getInputStream(): InputStream = customInput
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun getInetAddress(): InetAddress = delegate.inetAddress
        override fun getLocalAddress(): InetAddress = delegate.localAddress
        override fun getPort(): Int = delegate.port
        override fun getLocalPort(): Int = delegate.localPort
        override fun getRemoteSocketAddress(): SocketAddress = delegate.remoteSocketAddress
        override fun getLocalSocketAddress(): SocketAddress = delegate.localSocketAddress
        override fun getChannel() = delegate.channel
        override fun isConnected(): Boolean = delegate.isConnected
        override fun isBound(): Boolean = delegate.isBound
        override fun isClosed(): Boolean = delegate.isClosed
        override fun isInputShutdown(): Boolean = delegate.isInputShutdown
        override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown
        override fun shutdownInput() = delegate.shutdownInput()
        override fun shutdownOutput() = delegate.shutdownOutput()
        override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
        override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
        override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }
        override fun getKeepAlive(): Boolean = delegate.keepAlive
        override fun setReceiveBufferSize(size: Int) { delegate.receiveBufferSize = size }
        override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize
        override fun setSendBufferSize(size: Int) { delegate.sendBufferSize = size }
        override fun getSendBufferSize(): Int = delegate.sendBufferSize
        override fun setSoLinger(on: Boolean, linger: Int) = delegate.setSoLinger(on, linger)
        override fun getSoLinger(): Int = delegate.soLinger
        override fun setOOBInline(on: Boolean) { delegate.oobInline = on }
        override fun getOOBInline(): Boolean = delegate.oobInline
        override fun setTrafficClass(tc: Int) { delegate.trafficClass = tc }
        override fun getTrafficClass(): Int = delegate.trafficClass
        override fun close() = delegate.close()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val IDLE_TIMEOUT_MS = 120_000
        private const val MAX_HEADER_BYTES = 65_536
        private const val MAX_HTML_INJECT_BYTES = 4_000_000L

        private val EXEMPT_SUFFIXES = setOf(
            // DoH / DoT DNS providers (browsers pin/enforce CT on these; blocking DNS breaks all browsing)
            "cloudflare-dns.com", "dns.google", "dns.quad9.net", "dns.adguard-dns.com",
            "doh.opendns.com", "dns.nextdns.io",
            // Google / Chrome / Play services (strictly CT/pinned in Chrome & Android; ad domains are blocked at DNS/route level)
            "google.com", "google.ru", "googleapis.com", "gstatic.com", "googleusercontent.com",
            "gvt1.com", "gvt2.com", "android.com",
            // Banking, payments, government & auth
            "sberbank.ru", "online.sberbank.ru", "tbank.ru", "tinkoff.ru", "alfabank.ru",
            "vtb.ru", "gazprombank.ru", "raiffeisen.ru", "gosuslugi.ru", "nalog.gov.ru",
            "paypal.com", "stripe.com", "visa.com", "mastercard.com",
            // Messengers & app stores with strict pinning
            "telegram.org", "t.me", "whatsapp.com", "whatsapp.net", "signal.org",
            "fbcdn.net", "instagram.com", "apple.com", "icloud.com",
            // Banking / crypto / password managers
            "1password.com", "bitwarden.com", "binance.com", "bybit.com",
        )

        private val BLOCKED_EXACT_HOSTS = setOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "an.yandex.ru", "an.yandex.net", "yabs.yandex.ru", "yabs.yandex.net",
            "bs.yandex.ru", "awaps.yandex.ru", "ads.adfox.ru", "yandexadexchange.net",
            "ads.vk.com", "ad.mail.ru", "top-fwz1.mail.ru",
            "mc.yandex.ru", "mc.yandex.com", "pagead2.googlesyndication.com", "adservice.google.com",
            "ads.youtube.com", "app-measurement.com", "firebaselogging-pa.googleapis.com",
        )

        private val BLOCKED_URL_PATTERNS = listOf(
            "/pagead/", "/ptracking", "/api/stats/ads", "/get_midroll_info",
            "/youtubei/v1/player/ad_break", "/ad_data_204", "/adserver/",
            "/adfox/", "/ads/banner", "/ads/vast", "/vast.xml", "/vmap.xml",
            "/get-direct/", "/get-yabs_performance/", "/get-adfox/",
            "/yabs/", "/bs/meta/", "/bs/count/", "/an-yandex/", "/pcode/",
            "/preroll", "/midroll", "/telemetry/", "/metrika/", "/pixel.gif",
            "/doubleclick/", "ad_type=", "&adunit=", "?adunit=", "utm_ad=",
        )

        private const val COSMETIC_STYLE_TAG =
            "<style id=\"yptun-adblock-cosmetic\">" +
                "[id*=\"yandex_rtb\"],[class*=\"yandex_rtb\"]," +
                "[id^=\"ya_rtb\"],[class*=\"ya-rtb\"]," +
                "[id^=\"adfox_\"],[class*=\"adfox\"]," +
                ".serp-adv__item,[data-fast-name=\"adv\"],.AdvBanner,.adv-banner," +
                "[class*=\"DirectBanner\"],[class*=\"AdvCard\"]," +
                ".ytd-ad-slot-renderer,.ytp-ad-module,.ytp-ad-overlay-container," +
                ".video-ads,[aria-label=\"Реклама\"],[data-ad-slot]," +
                "ins.adsbygoogle,amp-ad,div[id^=\"google_ads_\"]" +
                "{display:none!important;visibility:hidden!important;height:0!important;}" +
                "</style>"
    }
}
