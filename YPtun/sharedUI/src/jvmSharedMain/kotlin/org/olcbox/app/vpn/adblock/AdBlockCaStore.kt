package org.olcbox.app.vpn.adblock

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Generates, persists, and serves a local RSA-2048 X.509 v3 Root CA and per-host SAN leaf
 * [SSLContext]s for root-free `Максимальный+` HTTPS ad filtering.
 *
 * Uses `bcprov-jdk18on` ASN.1 primitives directly so no extra `bcpkix` dependency is required.
 */
class AdBlockCaStore(private val storageDir: File) {

    data class CaMaterial(
        val certificate: X509Certificate,
        val privateKey: PrivateKey,
    )

    private val lock = Any()
    @Volatile
    private var cachedCa: CaMaterial? = null
    private val hostContexts = ConcurrentHashMap<String, SSLContext>()
    private val random = SecureRandom()

    fun caPemFile(): File = File(storageDir, "yptun-adblock-ca.crt")

    fun caDerFile(): File = File(storageDir, "yptun-adblock-ca.cer")

    private fun caKeystoreFile(): File = File(storageDir, "yptun-adblock-ca.p12")

    fun ensureCa(): CaMaterial {
        cachedCa?.let { return it }
        synchronized(lock) {
            cachedCa?.let { return it }
            storageDir.mkdirs()
            val p12File = caKeystoreFile()
            val loaded = if (p12File.exists()) runCatching { loadKeyStore(p12File) }.getOrNull() else null
            val material = loaded ?: generateAndSaveCa(p12File)
            writeExportFiles(material.certificate)
            cachedCa = material
            return material
        }
    }

    fun caDerBytes(): ByteArray = ensureCa().certificate.encoded

    fun caSha1Fingerprint(): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(caDerBytes())
        return digest.joinToString(":") { "%02X".format(it) }
    }

    fun sslContextForHost(host: String): SSLContext {
        val normalized = host.trim().lowercase().trimEnd('.')
        hostContexts[normalized]?.let { return it }
        if (hostContexts.size >= MAX_CACHED_HOSTS) {
            hostContexts.clear()
        }
        val ca = ensureCa()
        val leafPair = generateRsaKeyPair()
        val leafCert = signLeafCertificate(normalized, leafPair, ca)
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "leaf",
                leafPair.private,
                KEYSTORE_PASSWORD,
                arrayOf(leafCert, ca.certificate),
            )
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, KEYSTORE_PASSWORD)
        }
        val ctx = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, random)
        }
        hostContexts.putIfAbsent(normalized, ctx)
        return ctx
    }

    private fun loadKeyStore(p12File: File): CaMaterial? {
        val ks = KeyStore.getInstance("PKCS12")
        p12File.inputStream().use { ks.load(it, KEYSTORE_PASSWORD) }
        val key = ks.getKey(CA_ALIAS, KEYSTORE_PASSWORD) as? PrivateKey ?: return null
        val cert = ks.getCertificate(CA_ALIAS) as? X509Certificate ?: return null
        if (cert.notAfter.before(Date(System.currentTimeMillis() + 7L * 24 * 3600 * 1000))) {
            return null
        }
        return CaMaterial(cert, key)
    }

    private fun generateAndSaveCa(p12File: File): CaMaterial {
        val kp = generateRsaKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + 10L * 365 * 24 * 3600 * 1000)
        val subject = X500Name(CA_SUBJECT)
        val extGen = ExtensionsGenerator().apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
        }
        val cert = buildAndSignX509(
            issuer = subject,
            subject = subject,
            serial = BigInteger(63, random).abs().max(BigInteger.ONE),
            notBefore = notBefore,
            notAfter = notAfter,
            publicKeyEncoded = kp.public.encoded,
            extensions = extGen.generate(),
            signingKey = kp.private,
        )
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(CA_ALIAS, kp.private, KEYSTORE_PASSWORD, arrayOf(cert))
        }
        p12File.outputStream().use { ks.store(it, KEYSTORE_PASSWORD) }
        return CaMaterial(cert, kp.private)
    }

    private fun writeExportFiles(cert: X509Certificate) {
        val der = cert.encoded
        caDerFile().writeBytes(der)
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        caPemFile().writeText(
            "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n",
        )
    }

    private fun signLeafCertificate(
        host: String,
        leafPair: KeyPair,
        ca: CaMaterial,
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val notAfter = Date(now + 365L * 24 * 3600 * 1000)
        val isIp = isIpLiteral(host)
        val sanList = buildList {
            add(GeneralName(if (isIp) GeneralName.iPAddress else GeneralName.dNSName, host))
        }
        val extGen = ExtensionsGenerator().apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment),
            )
            addExtension(
                Extension.extendedKeyUsage,
                false,
                ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth),
            )
            addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(sanList.toTypedArray()),
            )
        }
        return buildAndSignX509(
            issuer = X500Name(CA_SUBJECT),
            subject = X500Name("CN=$host, O=YPtun AdBlock"),
            serial = BigInteger(63, random).abs().max(BigInteger.ONE),
            notBefore = notBefore,
            notAfter = notAfter,
            publicKeyEncoded = leafPair.public.encoded,
            extensions = extGen.generate(),
            signingKey = ca.privateKey,
        )
    }

    private fun buildAndSignX509(
        issuer: X500Name,
        subject: X500Name,
        serial: BigInteger,
        notBefore: Date,
        notAfter: Date,
        publicKeyEncoded: ByteArray,
        extensions: org.bouncycastle.asn1.x509.Extensions,
        signingKey: PrivateKey,
    ): X509Certificate {
        val sigAlg = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
        val tbsGen = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(serial))
            setSignature(sigAlg)
            setIssuer(issuer)
            setStartDate(Time(notBefore))
            setEndDate(Time(notAfter))
            setSubject(subject)
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(publicKeyEncoded))
            setExtensions(extensions)
        }
        val tbs = tbsGen.generateTBSCertificate()
        val tbsBytes = tbs.encoded
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(signingKey, random)
            update(tbsBytes)
        }.sign()
        val certSeq = DERSequence(
            ASN1EncodableVector().apply {
                add(tbs)
                add(sigAlg)
                add(DERBitString(signature))
            },
        )
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certSeq.encoded)) as X509Certificate
    }

    private fun generateRsaKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, random)
        }.generateKeyPair()

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        return parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    companion object {
        private const val CA_ALIAS = "yptun-adblock-ca"
        private const val CA_SUBJECT = "CN=YPtun AdBlock Local CA, O=YPtun, OU=AdBlock"
        private const val MAX_CACHED_HOSTS = 512
        private val KEYSTORE_PASSWORD = charArrayOf('y', 'p', 't', 'u', 'n', '-', 'c', 'a')
    }
}
