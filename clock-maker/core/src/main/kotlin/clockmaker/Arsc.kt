package clockmaker

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Edits resources.arsc: package name in the package header and strings in the global pool. */
object Arsc {
    fun patch(data: ByteArray, oldPackage: String, newPackage: String, f: (String) -> String?): ByteArray {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require((b.getShort(0).toInt() and 0xffff) == 0x0002) { "not a resource table" }
        val headerSize = b.getShort(2).toInt() and 0xffff
        val (pool, poolSize) = StringPool.parse(b, headerSize)
        for (i in pool.strings.indices) f(pool.strings[i])?.let { pool.strings[i] = it }
        val newPool = pool.write()
        val rest = data.copyOfRange(headerSize + poolSize, data.size)
        // set package name (UTF-16, 128 chars) in each package chunk
        var p = 0
        val rb = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN)
        while (p < rest.size) {
            val t = rb.getShort(p).toInt() and 0xffff
            val sz = rb.getInt(p + 4)
            if (t == 0x0200 && packageName(rb, p) == oldPackage) {
                for (i in 0 until 128) rb.putShort(p + 12 + i * 2, if (i < newPackage.length) newPackage[i].code.toShort() else 0)
            }
            p += sz
        }
        val out = ByteBuffer.allocate(headerSize + newPool.size + rest.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put(data, 0, headerSize); out.put(newPool); out.put(rest)
        out.putInt(4, out.capacity())
        return out.array()
    }

    private fun packageName(b: ByteBuffer, p: Int): String {
        val sb = StringBuilder()
        for (i in 0 until 128) { val c = b.getShort(p + 12 + i * 2).toInt() and 0xffff; if (c == 0) break; sb.append(c.toChar()) }
        return sb.toString()
    }
}
