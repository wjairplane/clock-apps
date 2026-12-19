package clockmaker

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.InvalidKeyException
import java.security.InvalidParameterException
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Provider
import java.security.Security
import java.security.Signature
import java.security.SignatureSpi
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Stands in for a key kept in the Android Keystore: its bytes can't be read, and it only signs with SHA-256,
 * the one digest Signer.kt allows. Any other digest fails with InvalidKeyException, as on the phone.
 */
class KeystoreLikeKey(val inner: PrivateKey) : PrivateKey {
    override fun getAlgorithm() = "RSA"
    override fun getFormat(): String? = null
    override fun getEncoded(): ByteArray? = null
}

class Sha256OnlySignature : SignatureSpi() {
    private var s: Signature? = null
    override fun engineInitSign(privateKey: PrivateKey) {
        if (privateKey !is KeystoreLikeKey) throw InvalidKeyException("not a test keystore key")
        s = Signature.getInstance("SHA256withRSA", "SunRsaSign").apply { initSign(privateKey.inner) }
    }
    override fun engineInitVerify(publicKey: PublicKey) = throw InvalidKeyException("sign only")
    override fun engineUpdate(b: Byte) = s!!.update(b)
    override fun engineUpdate(b: ByteArray, off: Int, len: Int) = s!!.update(b, off, len)
    override fun engineSign(): ByteArray = s!!.sign()
    override fun engineVerify(sigBytes: ByteArray) = throw IllegalStateException("sign only")
    @Deprecated("") override fun engineSetParameter(param: String?, value: Any?) = throw InvalidParameterException()
    @Deprecated("") override fun engineGetParameter(param: String?) = throw InvalidParameterException()
}

class SplitSigningTest {
    companion object {
        init {
            Security.addProvider(object : Provider("ClockMakerTestKeystore", "1.0", "SHA-256-only test keys") {
                init {
                    put("Signature.SHA256withRSA", Sha256OnlySignature::class.java.name)
                    put("Signature.SHA256withRSA SupportedKeyClasses", KeystoreLikeKey::class.java.name)
                }
            })
        }
    }

    private val dir: File = Files.createTempDirectory("clockmaker-test").toFile()

    private fun keystoreLikeKey(): Pair<PrivateKey, List<X509Certificate>> {
        val ks = File(dir, "test.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-alias", "t", "-dname", "CN=Test",
            "-validity", "3650", "-keystore", ks.path, "-storetype", "PKCS12", "-storepass", "android", "-keypass", "android",
        ).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        assertEquals(0, p.waitFor(), out)
        val store = KeyStore.getInstance("PKCS12").apply { FileInputStream(ks).use { load(it, "android".toCharArray()) } }
        val key = store.getKey("t", "android".toCharArray()) as PrivateKey
        return Pair(KeystoreLikeKey(key), listOf(store.getCertificate("t") as X509Certificate))
    }

    /** A compiled AndroidManifest.xml with just <manifest> and its attributes (no <uses-sdk>, like a config split). */
    internal fun manifest(vararg attrs: Pair<String, String>): ByteArray {
        val strings = mutableListOf("manifest")
        attrs.forEach { (n, v) -> strings.add(n); strings.add(v) }
        val pool = StringPool(strings, false, ByteArray(0), IntArray(0)).write()
        val startSize = 36 + 20 * attrs.size
        val start = ByteBuffer.allocate(startSize).order(ByteOrder.LITTLE_ENDIAN)
        start.putShort(Axml.START_ELEMENT.toShort()).putShort(16).putInt(startSize).putInt(1).putInt(-1)
        start.putInt(-1).putInt(0).putShort(20).putShort(20).putShort(attrs.size.toShort()).putShort(0).putShort(0).putShort(0)
        attrs.forEachIndexed { i, _ ->
            val name = 1 + 2 * i
            val value = name + 1
            start.putInt(-1).putInt(name).putInt(value).putShort(8).put(0).put(Axml.TYPE_STRING.toByte()).putInt(value)
        }
        val end = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        end.putShort(Axml.END_ELEMENT.toShort()).putShort(16).putInt(24).putInt(1).putInt(-1).putInt(-1).putInt(0)
        val body = ByteArrayOutputStream().apply { write(pool); write(start.array()); write(end.array()) }.toByteArray()
        val total = 8 + body.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0003).putShort(8).putInt(total).put(body).array()
    }

    private fun apk(name: String, manifest: ByteArray, extra: Pair<String, ByteArray>): File {
        val f = File(dir, name)
        ZipOutputStream(FileOutputStream(f)).use { z ->
            z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(manifest); z.closeEntry()
            z.putNextEntry(ZipEntry(extra.first)); z.write(extra.second); z.closeEntry()
        }
        return f
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    @Test fun clonesASplitAppWithAKeyThatOnlySignsSha256() {
        val base = apk("base-in.apk", manifest("package" to "com.example.browser"), "classes.txt" to "base".toByteArray())
        val split = apk(
            "split_config.arm64_v8a.apk",
            manifest("package" to "com.example.browser", "split" to "config.arm64_v8a"),
            "lib/arm64-v8a/libfake.so" to ByteArray(64) { it.toByte() },
        )
        val (key, certs) = keystoreLikeKey()
        val out = File(dir, "out")
        val r = ApkCloner.cloneAll(listOf(base, split), out, CloneOptions("com.example.browser2", null, clockFilters = false), key, certs)

        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk"), r.outputs.map { it.name })
        for (f in r.outputs) {
            // v2/v3 signatures live in the APK Signing Block, just before the central directory.
            val bytes = f.readBytes()
            assertTrue(indexOf(bytes, "APK Sig Block 42".toByteArray()) > 0, "${f.name} has no APK Signing Block")
            // No old-style v1 (JAR) signature is written: that is the SHA-1 signature the phone's key refused.
            ZipFile(f).use { z ->
                assertTrue(z.entries().asSequence().none { it.name.endsWith(".SF") || it.name.endsWith(".RSA") }, "${f.name} has a JAR signature")
            }
        }
    }

    /** Documents the bug: with no minimum SDK given, a split (no <uses-sdk>) is signed with SHA-1 and the key refuses. */
    @Test fun aSplitWithoutUsesSdkFailsWhenTheMinimumSdkIsLeftToApksig() {
        val split = apk(
            "split_config.xxhdpi.apk",
            manifest("package" to "com.example.browser", "split" to "config.xxhdpi"),
            "res/x.bin" to ByteArray(16),
        )
        val (key, certs) = keystoreLikeKey()
        val e = kotlin.test.assertFailsWith<Exception> { ApkCloner.sign(split, File(dir, "unfixed.apk"), key, certs, null) }
        assertTrue(e.message!!.contains("Failed to sign using signer"), e.toString())
    }

    @Test fun anExplicitMinimumSdkSignsTheSameSplit() {
        val split = apk(
            "split_config.ko.apk",
            manifest("package" to "com.example.browser", "split" to "config.ko"),
            "res/x.bin" to ByteArray(16),
        )
        val (key, certs) = keystoreLikeKey()
        val out = File(dir, "fixed.apk")
        ApkCloner.sign(split, out, key, certs, ApkCloner.SIGNING_MIN_SDK)
        assertTrue(indexOf(out.readBytes(), "APK Sig Block 42".toByteArray()) > 0)
    }
}
