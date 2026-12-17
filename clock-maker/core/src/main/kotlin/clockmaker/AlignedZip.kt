package clockmaker

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Small zip writer that aligns stored entries like zipalign (4 bytes; 16 KB for .so, which also satisfies 4 KB devices). */
class AlignedZip(private val out: OutputStream) {
    private var pos = 0L
    private class Rec(val name: ByteArray, val method: Int, val crc: Int, val csize: Int, val size: Int, val offset: Long)
    private val recs = ArrayList<Rec>()

    private fun write(b: ByteArray) { out.write(b); pos += b.size }

    fun add(name: String, data: ByteArray, stored: Boolean) {
        val nb = name.toByteArray(Charsets.UTF_8)
        val crc = CRC32().also { it.update(data) }.value.toInt()
        val payload: ByteArray; val method: Int
        if (stored) { payload = data; method = 0 } else { payload = deflate(data); method = 8 }
        val offset = pos
        var extra = ByteArray(0)
        if (stored) {
            val align = if (name.endsWith(".so")) 16384 else 4
            var pad = ((align - ((pos + 30 + nb.size) % align)) % align).toInt()
            if (pad in 1..3) pad += align
            if (pad > 0) extra = ByteBuffer.allocate(pad).order(ByteOrder.LITTLE_ENDIAN).putShort(0xD935.toShort()).putShort((pad - 4).toShort()).array()
        }
        val h = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(0x04034b50).putShort(20).putShort(0x0800).putShort(method.toShort()).putShort(0).putShort(0x21)
        h.putInt(crc).putInt(payload.size).putInt(data.size).putShort(nb.size.toShort()).putShort(extra.size.toShort())
        write(h.array()); write(nb); write(extra); write(payload)
        recs.add(Rec(nb, method, crc, payload.size, data.size, offset))
    }

    fun finish() {
        val cdStart = pos
        for (r in recs) {
            val c = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            c.putInt(0x02014b50).putShort(20).putShort(20).putShort(0x0800).putShort(r.method.toShort()).putShort(0).putShort(0x21)
            c.putInt(r.crc).putInt(r.csize).putInt(r.size).putShort(r.name.size.toShort()).putShort(0).putShort(0)
            c.putShort(0).putShort(0).putInt(0).putInt(r.offset.toInt())
            write(c.array()); write(r.name)
        }
        val cdSize = (pos - cdStart).toInt()
        val e = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        e.putInt(0x06054b50).putShort(0).putShort(0).putShort(recs.size.toShort()).putShort(recs.size.toShort())
        e.putInt(cdSize).putInt(cdStart.toInt()).putShort(0)
        write(e.array())
        out.flush()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(6, true); d.setInput(data); d.finish()
        val bo = ByteArrayOutputStream(data.size / 2 + 64)
        val buf = ByteArray(64 * 1024)
        while (!d.finished()) { val n = d.deflate(buf); bo.write(buf, 0, n) }
        d.end(); return bo.toByteArray()
    }
}
