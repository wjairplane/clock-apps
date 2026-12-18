package clockmaker

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * Checks an APK's native libraries the way Android's installer does. If the manifest says
 * extractNativeLibs="false", every native library under lib/ (the .so files) must be stored uncompressed and start on a page boundary;
 * otherwise the installer stops with INSTALL_FAILED_INVALID_APK "Failed to extract native libraries" (-2).
 * Compressed libraries are extracted on install, which fails if the data does not match its CRC.
 */
object NativeLibCheck {
    class Lib(val name: String, val stored: Boolean, val size: Long, val dataOffset: Long, val crcOk: Boolean)
    class Result(val extractNativeLibs: Boolean?, val libs: List<Lib>) {
        fun problems(page: Int = 4096): List<String> {
            val out = ArrayList<String>()
            for (l in libs) {
                if (!l.crcOk) out += "${l.name}: data does not match its CRC"
                if (extractNativeLibs == false) {
                    if (!l.stored) out += "${l.name}: compressed, but the manifest says extractNativeLibs=false"
                    else if (l.dataOffset % page != 0L) out += "${l.name}: starts at offset ${l.dataOffset} (not a multiple of $page)"
                }
            }
            return out
        }
        fun summary(): String {
            val s = libs.count { it.stored }
            return "${libs.size} native libs ($s stored, ${libs.size - s} compressed), extractNativeLibs=${extractNativeLibs ?: "default"}"
        }
    }

    fun inspect(f: File): Result = ZipFile(f).use { zf ->
        val offsets = readOffsets(f)
        var flag: Boolean? = null
        zf.getEntry("AndroidManifest.xml")?.let { e ->
            val mx = Axml.parse(zf.getInputStream(e).readBytes())
            val app = mx.elements().firstOrNull { mx.elementName(it) == "application" }
            val a = app?.attrs?.firstOrNull { mx.attrName(it) == "extractNativeLibs" }
            if (a != null) flag = a.data != 0
        }
        val libs = ArrayList<Lib>()
        RandomAccessFile(f, "r").use { raf ->
            for (e in zf.entries()) {
                if (!(e.name.startsWith("lib/") && e.name.endsWith(".so"))) continue
                val hdr = ByteArray(30)
                raf.seek(offsets.getValue(e.name))
                raf.readFully(hdr)
                val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                val dataOffset = offsets.getValue(e.name) + 30 + (bb.getShort(26).toInt() and 0xffff) + (bb.getShort(28).toInt() and 0xffff)
                val crc = CRC32()
                var n = 0L
                runCatching {
                    zf.getInputStream(e).use { s ->
                        val buf = ByteArray(1 shl 16)
                        while (true) { val r = s.read(buf); if (r < 0) break; crc.update(buf, 0, r); n += r }
                    }
                }
                libs += Lib(e.name, e.method == java.util.zip.ZipEntry.STORED, e.size, dataOffset, crc.value == e.crc && n == e.size)
            }
        }
        Result(flag, libs)
    }

    /** Reads name -> local header offset straight from the central directory. */
    internal fun readOffsets(f: File): Map<String, Long> = RandomAccessFile(f, "r").use { raf ->
        val len = raf.length()
        val tail = ByteArray(minOf(len, 65557L).toInt())
        raf.seek(len - tail.size); raf.readFully(tail)
        var p = tail.size - 22
        while (p >= 0 && !(tail[p].toInt() == 0x50 && tail[p + 1].toInt() == 0x4b && tail[p + 2].toInt() == 5 && tail[p + 3].toInt() == 6)) p--
        require(p >= 0) { "no end of central directory" }
        val eb = ByteBuffer.wrap(tail, p, 22).order(ByteOrder.LITTLE_ENDIAN)
        val count = eb.getShort(p + 10).toInt() and 0xffff
        val cdOff = eb.getInt(p + 16).toLong() and 0xffffffffL
        val cdSize = eb.getInt(p + 12).toLong() and 0xffffffffL
        val cd = ByteArray(cdSize.toInt()); raf.seek(cdOff); raf.readFully(cd)
        val bb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        val m = HashMap<String, Long>()
        var q = 0
        repeat(count) {
            val nl = bb.getShort(q + 28).toInt() and 0xffff
            val el = bb.getShort(q + 30).toInt() and 0xffff
            val cl = bb.getShort(q + 32).toInt() and 0xffff
            val off = bb.getInt(q + 42).toLong() and 0xffffffffL
            m[String(cd, q + 46, nl, Charsets.UTF_8)] = off
            q += 46 + nl + el + cl
        }
        m
    }
}
