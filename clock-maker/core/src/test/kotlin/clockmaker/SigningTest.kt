package clockmaker

import com.android.apksig.ApkVerifier
import java.io.File
import java.math.BigInteger
import java.security.InvalidKeyException
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.Signature
import java.security.SignatureException
import java.security.SignatureSpi
import java.security.cert.X509Certificate
import java.util.Date
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/**
 * The Android Keystore key Clock Maker signs with is opaque and only allows SHA-256. A config split has no
 * uses-sdk, so apksig used to assume a very old Android version and add a SHA-1 JAR signature, which that key
 * refuses ("Failed to sign using signer CLONE").
 */
class SigningTest {
    /** An opaque key that only [KeystoreLikeProvider] can use, like an Android Keystore key. */
    private class OpaqueKey(val inner: PrivateKey) : PrivateKey {
        override fun getAlgorithm() = "RSA"
        override fun getFormat(): String? = null
        override fun getEncoded(): ByteArray? = null
    }

    private class Sha256Spi : SignatureSpi() {
        private var delegate: Signature? = null
        override fun engineInitVerify(publicKey: PublicKey?) = throw InvalidKeyException("verification is not done by this provider")
        override fun engineInitSign(privateKey: PrivateKey?) {
            val k = privateKey as? OpaqueKey ?: throw InvalidKeyException("not a keystore key")
            delegate = Signature.getInstance("SHA256withRSA", "SunRsaSign").apply { initSign(k.inner) }
        }
        override fun engineUpdate(b: Byte) = delegate!!.update(b)
        override fun engineUpdate(b: ByteArray, off: Int, len: Int) = delegate!!.update(b, off, len)
        override fun engineSign(): ByteArray = delegate!!.sign()
        override fun engineVerify(sigBytes: ByteArray?): Boolean = false
        @Deprecated("not used") override fun engineSetParameter(p: String?, v: Any?) {}
        @Deprecated("not used") override fun engineGetParameter(p: String?): Any? = null
    }

    private class Sha1Spi : SignatureSpi() {
        override fun engineInitVerify(publicKey: PublicKey?) = throw InvalidKeyException("verification is not done by this provider")
        override fun engineInitSign(privateKey: PrivateKey?) = throw InvalidKeyException("Incompatible digest: SHA-1 is not allowed for this key")
        override fun engineUpdate(b: Byte) {}
        override fun engineUpdate(b: ByteArray, off: Int, len: Int) {}
        override fun engineSign(): ByteArray = throw SignatureException("unreachable")
        override fun engineVerify(sigBytes: ByteArray?): Boolean = false
        @Deprecated("not used") override fun engineSetParameter(p: String?, v: Any?) {}
        @Deprecated("not used") override fun engineGetParameter(p: String?): Any? = null
    }

    private val keystoreLike = object : Provider("KeystoreLike", "1.0", "opaque keys, SHA-256 only") {
        init {
            putService(object : Service(this, "Signature", "SHA256withRSA", Sha256Spi::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = Sha256Spi()
            })
            putService(object : Service(this, "Signature", "SHA1withRSA", Sha1Spi::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = Sha1Spi()
            })
        }
    }

    @BeforeTest fun install() { Security.insertProviderAt(keystoreLike, 1) }
    @AfterTest fun remove() { Security.removeProvider("KeystoreLike") }

    private fun keyAndCert(): Pair<PrivateKey, X509Certificate> {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Name("CN=test")
        val now = System.currentTimeMillis()
        val cert = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 1000), Date(now + 100_000_000), name, kp.public)
                .build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private)),
        )
        return OpaqueKey(kp.private) to cert
    }

    private fun fixture(): File {
        val f = File.createTempFile("split", ".apk")
        f.deleteOnExit()
        javaClass.getResourceAsStream("/split-no-uses-sdk.apk")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    @Test fun splitWithoutUsesSdkFailsWhenMinSdkIsLeftToApksig() {
        val (key, cert) = keyAndCert()
        val out = File.createTempFile("out", ".apk").apply { deleteOnExit() }
        val e = assertFailsWith<Exception> { ApkCloner.sign(fixture(), out, key, listOf(cert), null) }
        assertTrue(e.message!!.contains("Failed to sign using signer"), e.toString())
    }

    @Test fun splitWithoutUsesSdkSignsWithoutSha1WhenMinSdkIsSet() {
        val (key, cert) = keyAndCert()
        val out = File.createTempFile("out", ".apk").apply { deleteOnExit() }
        ApkCloner.sign(fixture(), out, key, listOf(cert), 24)
        val r = ApkVerifier.Builder(out).setMinCheckedPlatformVersion(24).build().verify()
        assertTrue(r.isVerified, r.errors.toString())
        assertFalse(r.isVerifiedUsingV1Scheme)
        assertTrue(r.isVerifiedUsingV2Scheme)
        assertEquals(cert.encoded.toList(), r.signerCertificates.single().encoded.toList())
        java.util.zip.ZipFile(out).use { z -> assertTrue(z.entries().asSequence().none { it.name.endsWith(".SF") || it.name.endsWith(".RSA") }) }
    }
}
