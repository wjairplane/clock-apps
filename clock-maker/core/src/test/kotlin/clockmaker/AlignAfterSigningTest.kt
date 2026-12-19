package clockmaker

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlignAfterSigningTest {
    private val dir = Files.createTempDirectory("align").toFile()

    private fun key(): Pair<PrivateKey, List<X509Certificate>> {
        val ks = File(dir, "k.p12")
        val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-keyalg", "RSA",
            "-keysize", "2048", "-alias", "t", "-dname", "CN=T", "-validity", "3650", "-keystore", ks.path,
            "-storetype", "PKCS12", "-storepass", "android", "-keypass", "android").redirectErrorStream(true).start()
        p.inputStream.readBytes(); assertEquals(0, p.waitFor())
        val s = KeyStore.getInstance("PKCS12").apply { FileInputStream(ks).use { load(it, "android".toCharArray()) } }
        return Pair(s.getKey("t", "android".toCharArray()) as PrivateKey, listOf(s.getCertificate("t") as X509Certificate))
    }

    @Test fun libsStayAlignedAfterSigning() {
        val src = File(dir, "u.apk")
        FileOutputStream(src).use { o ->
            val z = AlignedZip(o)
            z.add("AndroidManifest.xml", SplitSigningTest().manifest("package" to "com.example.x"), false)
            z.add("resources.arsc", ByteArray(100003) { (it % 251).toByte() }, true)
            for (i in 0 until 300) z.add("res/a$i.xml", ByteArray(37 + i), i % 2 == 0)
            val rnd = java.util.Random(1)
            for ((i, sz) in listOf(100, 5000, 70000, 3_000_001, 17, 16384, 9999999).withIndex())
                z.add("lib/arm64-v8a/libt$i.so", ByteArray(sz).also { rnd.nextBytes(it) }, true)
            z.add("classes.dex", ByteArray(12345), false)
            z.finish()
        }
        val before = NativeLibCheck.inspect(src)
        val (k, c) = key()
        val out = File(dir, "s.apk")
        ApkCloner.sign(src, out, k, c, 24)
        val after = NativeLibCheck.inspect(out)
        println("before " + before.libs.map { it.dataOffset % 4096 } + " after " + after.libs.map { it.dataOffset % 4096 })
        assertTrue(before.libs.all { it.dataOffset % 4096 == 0L }, "unsigned misaligned")
        assertTrue(after.libs.all { it.dataOffset % 4096 == 0L }, "signed misaligned: " + after.libs.map { it.dataOffset % 4096 })
    }
}
