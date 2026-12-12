package clockmaker

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal editor for compiled (binary) Android XML. Parses the chunk list, lets the caller
 * rewrite pool strings and attribute values, and insert new elements, then writes it back.
 */
class Axml private constructor(
    val pool: StringPool,
    private val chunks: MutableList<ByteArray>, // everything after the string pool, raw
) {
    companion object {
        const val TYPE_STRING = 3
        const val START_ELEMENT = 0x0102
        const val END_ELEMENT = 0x0103
        const val NO_INDEX = -1

        fun isAxml(data: ByteArray) = data.size > 8 && data[0].toInt() == 0x03 && data[1].toInt() == 0x00 && data[2].toInt() == 0x08 && data[3].toInt() == 0x00

        fun parse(data: ByteArray): Axml {
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 8
            val (pool, poolSize) = StringPool.parse(b, pos)
            pos += poolSize
            val chunks = ArrayList<ByteArray>()
            while (pos < data.size) {
                val size = b.getInt(pos + 4)
                chunks.add(data.copyOfRange(pos, pos + size)); pos += size
            }
            return Axml(pool, chunks)
        }
    }

    private fun buf(c: ByteArray) = ByteBuffer.wrap(c).order(ByteOrder.LITTLE_ENDIAN)
    private fun type(c: ByteArray) = buf(c).getShort(0).toInt() and 0xffff

    class Attr(val chunk: ByteArray, val off: Int) {
        private val b get() = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
        var ns: Int get() = b.getInt(off); set(v) { b.putInt(off, v) }
        var name: Int get() = b.getInt(off + 4); set(v) { b.putInt(off + 4, v) }
        var raw: Int get() = b.getInt(off + 8); set(v) { b.putInt(off + 8, v) }
        var dataType: Int get() = chunk[off + 15].toInt() and 0xff; set(v) { chunk[off + 15] = v.toByte() }
        var data: Int get() = b.getInt(off + 16); set(v) { b.putInt(off + 16, v) }
    }

    class Element(val index: Int, val chunk: ByteArray, val nameIdx: Int, val attrs: List<Attr>)

    /** All start-element chunks in document order. */
    fun elements(): List<Element> {
        val res = ArrayList<Element>()
        for ((i, c) in chunks.withIndex()) {
            if (type(c) != START_ELEMENT) continue
            val b = buf(c)
            val name = b.getInt(20)
            val attrStart = b.getShort(24).toInt() and 0xffff
            val attrSize = b.getShort(26).toInt() and 0xffff
            val count = b.getShort(28).toInt() and 0xffff
            val attrs = (0 until count).map { Attr(c, 16 + attrStart + it * attrSize) }
            res.add(Element(i, c, name, attrs))
        }
        return res
    }

    fun elementName(e: Element) = pool.strings[e.nameIdx]
    fun attrName(a: Attr) = if (a.name >= 0) pool.strings[a.name] else ""
    fun attrString(a: Attr): String? = when {
        a.dataType == TYPE_STRING -> pool.strings[a.data]
        a.raw != NO_INDEX -> pool.strings[a.raw]
        else -> null
    }

    fun setAttrString(a: Attr, value: String) {
        val idx = pool.add(value)
        a.raw = idx; a.dataType = TYPE_STRING; a.data = idx
    }

    /** Rewrites every pool string through [f] (null = unchanged). */
    fun mapStrings(f: (String) -> String?): Boolean {
        var changed = false
        for (i in pool.strings.indices) f(pool.strings[i])?.let { pool.strings[i] = it; changed = true }
        return changed
    }

    /**
     * Inserts, just before the END_ELEMENT of [parent], a new element [tag] with the given
     * android:name value, optionally with children. All new text is appended to the pool.
     * [nsIdx]/[nameAttrIdx] come from an existing android:name attribute.
     */
    fun appendChildTree(parent: Element, tree: Node, nsIdx: Int, nameAttrIdx: Int) {
        // find matching end element for parent
        var depth = 0
        var endAt = -1
        for (i in parent.index until chunks.size) {
            when (type(chunks[i])) {
                START_ELEMENT -> depth++
                END_ELEMENT -> { depth--; if (depth == 0) { endAt = i; break } }
            }
        }
        require(endAt > 0) { "no end element" }
        val out = ArrayList<ByteArray>()
        emit(tree, nsIdx, nameAttrIdx, out)
        chunks.addAll(endAt, out)
    }

    class Node(val tag: String, val nameValue: String?, val children: List<Node> = emptyList())

    private fun emit(n: Node, nsIdx: Int, nameAttrIdx: Int, out: MutableList<ByteArray>) {
        val tagIdx = pool.indexOf(n.tag).let { if (it >= 0) it else pool.add(n.tag) }
        val hasAttr = n.nameValue != null
        val size = 36 + (if (hasAttr) 20 else 0)
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(START_ELEMENT.toShort()).putShort(16).putInt(size).putInt(0).putInt(-1)
        b.putInt(-1).putInt(tagIdx).putShort(20).putShort(20).putShort(if (hasAttr) 1 else 0).putShort(0).putShort(0).putShort(0)
        if (hasAttr) {
            val vi = pool.indexOf(n.nameValue!!).let { if (it >= 0) it else pool.add(n.nameValue) }
            b.putInt(nsIdx).putInt(nameAttrIdx).putInt(vi).putShort(8).put(0).put(TYPE_STRING.toByte()).putInt(vi)
        }
        out.add(b.array())
        n.children.forEach { emit(it, nsIdx, nameAttrIdx, out) }
        val e = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        e.putShort(END_ELEMENT.toShort()).putShort(16).putInt(24).putInt(0).putInt(-1).putInt(-1).putInt(tagIdx)
        out.add(e.array())
    }

    fun write(): ByteArray {
        val poolBytes = pool.write()
        val body = ByteArrayOutputStream()
        body.write(poolBytes)
        chunks.forEach { body.write(it) }
        val total = 8 + body.size()
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(0x0003).putShort(8).putInt(total).put(body.toByteArray())
        return out.array()
    }
}
