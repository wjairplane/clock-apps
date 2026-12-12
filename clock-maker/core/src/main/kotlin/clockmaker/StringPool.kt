package clockmaker

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android binary string pool (RES_STRING_POOL_TYPE). Only supports edits that keep existing
 * string indexes stable (replace in place, or append), so style spans and every reference in
 * the rest of the file stay valid.
 */
class StringPool(val strings: MutableList<String>, private val utf8: Boolean, private val styleBytes: ByteArray, private val styleOffsets: IntArray) {
    fun add(s: String): Int {
        strings.add(s); return strings.size - 1
    }

    fun indexOf(s: String) = strings.indexOf(s)

    fun write(): ByteArray {
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            offsets[i] = data.size()
            if (utf8) {
                val b = s.toByteArray(Charsets.UTF_8)
                writeLen8(data, s.length); writeLen8(data, b.size); data.write(b); data.write(0)
            } else {
                writeLen16(data, s.length)
                val bb = ByteBuffer.allocate(s.length * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (c in s) bb.putShort(c.code.toShort())
                data.write(bb.array()); data.write(0); data.write(0)
            }
        }
        while (data.size() % 4 != 0) data.write(0)
        val styleCount = styleOffsets.size
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4 + styleCount * 4
        val stylesStart = if (styleCount > 0) stringsStart + data.size() else 0
        val total = stringsStart + data.size() + styleBytes.size
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(0x0001).putShort(headerSize.toShort()).putInt(total)
        out.putInt(strings.size).putInt(styleCount).putInt(if (utf8) 0x100 else 0)
        out.putInt(stringsStart).putInt(stylesStart)
        offsets.forEach { out.putInt(it) }
        styleOffsets.forEach { out.putInt(it) }
        out.put(data.toByteArray()); out.put(styleBytes)
        return out.array()
    }

    private fun writeLen8(o: ByteArrayOutputStream, n: Int) {
        if (n > 0x7f) { o.write((n shr 8) or 0x80); o.write(n and 0xff) } else o.write(n)
    }

    private fun writeLen16(o: ByteArrayOutputStream, n: Int) {
        if (n > 0x7fff) {
            o.write(((n shr 16) or 0x8000) and 0xff); o.write((((n shr 16) or 0x8000) shr 8) and 0xff)
            o.write(n and 0xff); o.write((n shr 8) and 0xff)
        } else { o.write(n and 0xff); o.write((n shr 8) and 0xff) }
    }

    companion object {
        /** [pos] is the offset of the chunk header in [b]. */
        fun parse(b: ByteBuffer, pos: Int): Pair<StringPool, Int> {
            b.order(ByteOrder.LITTLE_ENDIAN)
            require((b.getShort(pos).toInt() and 0xffff) == 0x0001) { "not a string pool" }
            val size = b.getInt(pos + 4)
            val count = b.getInt(pos + 8)
            val styleCount = b.getInt(pos + 12)
            val flags = b.getInt(pos + 16)
            val stringsStart = b.getInt(pos + 20)
            val stylesStart = b.getInt(pos + 24)
            val utf8 = flags and 0x100 != 0
            val list = ArrayList<String>(count)
            for (i in 0 until count) {
                var p = pos + stringsStart + b.getInt(pos + 28 + i * 4)
                if (utf8) {
                    var n = b.get(p).toInt() and 0xff; p++
                    if (n and 0x80 != 0) { n = ((n and 0x7f) shl 8) or (b.get(p).toInt() and 0xff); p++ }
                    var bl = b.get(p).toInt() and 0xff; p++
                    if (bl and 0x80 != 0) { bl = ((bl and 0x7f) shl 8) or (b.get(p).toInt() and 0xff); p++ }
                    val arr = ByteArray(bl); for (k in 0 until bl) arr[k] = b.get(p + k)
                    list.add(String(arr, Charsets.UTF_8))
                } else {
                    var n = b.getShort(p).toInt() and 0xffff; p += 2
                    if (n and 0x8000 != 0) { n = ((n and 0x7fff) shl 16) or (b.getShort(p).toInt() and 0xffff); p += 2 }
                    val sb = StringBuilder(n)
                    for (k in 0 until n) sb.append((b.getShort(p + k * 2).toInt() and 0xffff).toChar())
                    list.add(sb.toString())
                }
            }
            val styleOffsets = IntArray(styleCount) { b.getInt(pos + 28 + count * 4 + it * 4) }
            val styleBytes = if (styleCount > 0) ByteArray(pos + size - (pos + stylesStart)).also {
                for (k in it.indices) it[k] = b.get(pos + stylesStart + k)
            } else ByteArray(0)
            return Pair(StringPool(list, utf8, styleBytes, styleOffsets), size)
        }
    }
}
