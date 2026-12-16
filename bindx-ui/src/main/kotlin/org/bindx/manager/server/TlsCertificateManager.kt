package org.bindx.manager.server

import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Generates and manages a self-signed X.509 v3 ECDSA P-256 certificate for the local/LAN
 * OpenAI-compatible HTTPS server (SEC-08.1).
 *
 * Pure JVM/Android ASN.1 DER implementation (no BouncyCastle dependency).
 */
class TlsCertificateManager(
    private val keystoreFile: File,
    private val passwordProvider: () -> CharArray,
) {
    data class TlsMaterial(
        val sslContext: SSLContext,
        val certificate: X509Certificate,
        val fingerprintSha256: String,
    )

    fun loadOrGenerate(
        sanDnsNames: List<String> = listOf("localhost"),
        sanIpAddresses: List<InetAddress> = defaultSanIps(),
        forceRegenerate: Boolean = false,
    ): TlsMaterial {
        val password = passwordProvider()
        if (!forceRegenerate && keystoreFile.exists()) {
            val loaded = runCatching { loadFromFile(password) }.getOrNull()
            if (loaded != null && isCertificateValidForIps(loaded.certificate, sanIpAddresses)) {
                return loaded
            }
        }
        return generateAndSave(password, sanDnsNames, sanIpAddresses)
    }

    fun exportPem(certificate: X509Certificate): String {
        val b64 = java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded)
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }

    fun writeCertFile(certificate: X509Certificate, outFile: File): File {
        outFile.parentFile?.mkdirs()
        outFile.writeText(exportPem(certificate), Charsets.UTF_8)
        return outFile
    }

    private fun loadFromFile(password: CharArray): TlsMaterial {
        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        keystoreFile.inputStream().use { ks.load(it, password) }
        val cert = ks.getCertificate(CERT_ALIAS) as? X509Certificate
            ?: error("Missing X509 certificate in keystore")
        cert.checkValidity()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, null, SecureRandom())
        return TlsMaterial(
            sslContext = sslContext,
            certificate = cert,
            fingerprintSha256 = sha256Fingerprint(cert),
        )
    }

    private fun isCertificateValidForIps(cert: X509Certificate, requiredIps: List<InetAddress>): Boolean {
        val now = Date()
        if (now.before(cert.notBefore) || now.after(cert.notAfter)) return false
        val existingIps = cert.subjectAlternativeNames
            ?.filter { it.size >= 2 && it[0] == 7 }
            ?.mapNotNull { (it[1] as? String)?.let { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() } }
            ?.toSet()
            ?: emptySet()
        return requiredIps.all { it in existingIps }
    }

    private fun generateAndSave(
        password: CharArray,
        sanDnsNames: List<String>,
        sanIpAddresses: List<InetAddress>,
    ): TlsMaterial {
        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }.generateKeyPair()

        val certBytes = buildSelfSignedX509Der(
            keyPair = keyPair,
            commonName = "BindX Local API Server",
            organization = "BindX",
            sanDnsNames = sanDnsNames.distinct(),
            sanIpAddresses = sanIpAddresses.distinct(),
            validityDays = 365L * 3L,
        )

        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = certFactory.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate

        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        ks.load(null, password)
        ks.setKeyEntry(CERT_ALIAS, keyPair.private, password, arrayOf(cert))

        keystoreFile.parentFile?.mkdirs()
        keystoreFile.outputStream().use { ks.store(it, password) }

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, null, SecureRandom())

        return TlsMaterial(
            sslContext = sslContext,
            certificate = cert,
            fingerprintSha256 = sha256Fingerprint(cert),
        )
    }

    companion object {
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val CERT_ALIAS = "bindx_local_api"

        fun defaultSanIps(): List<InetAddress> {
            val ips = linkedSetOf<InetAddress>()
            ips.add(InetAddress.getByName("127.0.0.1"))
            ips.add(InetAddress.getByName("::1"))
            ips.addAll(NetworkAddressResolver.getAllLocalIpAddresses())
            return ips.toList()
        }

        fun sha256Fingerprint(cert: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return digest.joinToString(":") { "%02X".format(it) }
        }

        fun generateRandomPassword(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return runCatching {
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            }.getOrElse {
                Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)
            }
        }

        internal fun buildSelfSignedX509Der(
            keyPair: java.security.KeyPair,
            commonName: String,
            organization: String,
            sanDnsNames: List<String>,
            sanIpAddresses: List<InetAddress>,
            validityDays: Long,
        ): ByteArray {
            val nowMs = System.currentTimeMillis()
            val notBefore = Date(nowMs - 60_000L * 5L) // 5 min clock-skew cushion
            val notAfter = Date(nowMs + validityDays * 86_400_000L)

            val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val serial = BigInteger(1, serialBytes)

            val sigAlgId = derSequence(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2))) // ecdsa-with-SHA256
            val name = derSequence(
                derSet(derSequence(derOid(intArrayOf(2, 5, 4, 10)), derUtf8String(organization))),
                derSet(derSequence(derOid(intArrayOf(2, 5, 4, 3)), derUtf8String(commonName))),
            )
            val validity = derSequence(derTime(notBefore), derTime(notAfter))
            val subjectPublicKeyInfo = keyPair.public.encoded

            // Extensions
            val extensions = mutableListOf<ByteArray>()
            // BasicConstraints (2.5.29.19): CA=FALSE
            extensions.add(
                derExtension(
                    oid = intArrayOf(2, 5, 29, 19),
                    critical = true,
                    value = derSequence(),
                ),
            )
            // KeyUsage (2.5.29.15): digitalSignature (bit 0) + keyEncipherment (bit 2) = 0xA0, 5 unused bits
            extensions.add(
                derExtension(
                    oid = intArrayOf(2, 5, 29, 15),
                    critical = true,
                    value = derBitString(byteArrayOf(0xA0.toByte()), unusedBits = 5),
                ),
            )
            // ExtKeyUsage (2.5.29.37): serverAuth (1.3.6.1.5.5.7.3.1)
            extensions.add(
                derExtension(
                    oid = intArrayOf(2, 5, 29, 37),
                    critical = false,
                    value = derSequence(derOid(intArrayOf(1, 3, 6, 1, 5, 5, 7, 3, 1))),
                ),
            )
            // SubjectAltName (2.5.29.17)
            val sanEntries = mutableListOf<ByteArray>()
            for (dns in sanDnsNames) {
                sanEntries.add(derTag(0x82, dns.toByteArray(Charsets.US_ASCII)))
            }
            for (ip in sanIpAddresses) {
                sanEntries.add(derTag(0x87, ip.address))
            }
            if (sanEntries.isNotEmpty()) {
                extensions.add(
                    derExtension(
                        oid = intArrayOf(2, 5, 29, 17),
                        critical = false,
                        value = derSequence(*sanEntries.toTypedArray()),
                    ),
                )
            }

            val tbsCertificate = derSequence(
                derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3
                derInteger(serial),
                sigAlgId,
                name,
                validity,
                name,
                subjectPublicKeyInfo,
                derExplicitTag(3, derSequence(*extensions.toTypedArray())),
            )

            val signature = Signature.getInstance("SHA256withECDSA").apply {
                initSign(keyPair.private)
                update(tbsCertificate)
            }.sign()

            return derSequence(
                tbsCertificate,
                sigAlgId,
                derBitString(signature, unusedBits = 0),
            )
        }

        private fun derExtension(oid: IntArray, critical: Boolean, value: ByteArray): ByteArray = if (critical) {
            derSequence(derOid(oid), derBoolean(true), derOctetString(value))
        } else {
            derSequence(derOid(oid), derOctetString(value))
        }

        private fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            writeDerLength(out, content.size)
            out.write(content)
            return out.toByteArray()
        }

        private fun derExplicitTag(tagNumber: Int, content: ByteArray): ByteArray = derTag(0xA0 or tagNumber, content)

        private fun derSequence(vararg elements: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (el in elements) out.write(el)
            return derTag(0x30, out.toByteArray())
        }

        private fun derSet(vararg elements: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (el in elements) out.write(el)
            return derTag(0x31, out.toByteArray())
        }

        private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

        private fun derBoolean(value: Boolean): ByteArray = derTag(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

        private fun derBitString(bytes: ByteArray, unusedBits: Int): ByteArray {
            val content = ByteArray(bytes.size + 1)
            content[0] = unusedBits.toByte()
            System.arraycopy(bytes, 0, content, 1, bytes.size)
            return derTag(0x03, content)
        }

        private fun derOctetString(bytes: ByteArray): ByteArray = derTag(0x04, bytes)

        private fun derUtf8String(text: String): ByteArray = derTag(0x0C, text.toByteArray(Charsets.UTF_8))

        private fun derTime(date: Date): ByteArray {
            val sdf = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return derTag(0x17, sdf.format(date).toByteArray(Charsets.US_ASCII))
        }

        private fun derOid(arcs: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arcs[0] * 40 + arcs[1])
            for (i in 2 until arcs.size) {
                writeBase128(out, arcs[i])
            }
            return derTag(0x06, out.toByteArray())
        }

        private fun writeBase128(out: ByteArrayOutputStream, value: Int) {
            if (value < 128) {
                out.write(value)
                return
            }
            val buf = ByteArray(5)
            var idx = 4
            var v = value
            buf[idx--] = (v and 0x7F).toByte()
            v = v ushr 7
            while (v > 0) {
                buf[idx--] = ((v and 0x7F) or 0x80).toByte()
                v = v ushr 7
            }
            out.write(buf, idx + 1, 4 - idx)
        }

        private fun writeDerLength(out: ByteArrayOutputStream, length: Int) {
            if (length < 128) {
                out.write(length)
            } else {
                val bytes = mutableListOf<Byte>()
                var rem = length
                while (rem > 0) {
                    bytes.add(0, (rem and 0xFF).toByte())
                    rem = rem ushr 8
                }
                out.write(0x80 or bytes.size)
                for (b in bytes) out.write(b.toInt() and 0xFF)
            }
        }
    }
}
