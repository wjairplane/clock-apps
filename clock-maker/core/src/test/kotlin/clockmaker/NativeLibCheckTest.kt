package clockmaker

import java.io.File
import java.io.FileOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeLibCheckTest {
    private fun apk(stored: Boolean): File {
        val f = File.createTempFile("nlc", ".zip")
        FileOutputStream(f).use { o ->
            val z = AlignedZip(o)
            z.add("lib/arm64-v8a/libx.so", ByteArray(10000) { (it * 7).toByte() }, stored)
            z.finish()
        }
        return f
    }

    @Test fun storedLibsAreAligned() {
        val r = NativeLibCheck.inspect(apk(true))
        assertEquals(1, r.libs.size)
        assertTrue(r.libs[0].stored && r.libs[0].crcOk)
        assertEquals(0L, r.libs[0].dataOffset % 16384)
        assertTrue(r.problems().isEmpty())
    }

    @Test fun compressedLibsHaveValidCrc() {
        val r = NativeLibCheck.inspect(apk(false))
        assertTrue(!r.libs[0].stored && r.libs[0].crcOk)
    }
}
