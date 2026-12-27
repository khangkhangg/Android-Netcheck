package org.netcheck.app.lists

import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

private const val VERSION = 1

/** One list in its compact form. Unused parts stay empty. [map] keys start with their kind, such as "d:" for domains. */
internal class Table(
    val entries: Int,
    val v4: Ranges = Ranges.EMPTY,
    val v6: Ranges = Ranges.EMPTY,
    val names: List<String> = emptyList(),
    val hashes: LongArray = LongArray(0),
    val map: Map<String, String> = emptyMap(),
) {
    /** False matches need equal 64-bit hashes: about 1 in 50 trillion per lookup for 360,000 domains. */
    fun hasDomain(name: String) = hashes.binarySearch(hash64(name)) >= 0

    fun rangeName(ip: Ip): String? = names.getOrNull((if (ip.v6) v6 else v4).find(ip.value))

    fun write(file: File) = DataOutputStream(BufferedOutputStream(file.outputStream())).use { out ->
        fun text(s: String) {
            val bytes = s.toByteArray()
            out.writeInt(bytes.size)
            out.write(bytes)
        }
        fun longs(a: LongArray) {
            out.writeInt(a.size)
            for (v in a) out.writeLong(v)
        }
        out.writeInt(VERSION)
        out.writeInt(entries)
        for (r in listOf(v4, v6)) {
            longs(r.starts)
            for (v in r.values) out.writeInt(v)
        }
        longs(hashes)
        out.writeInt(names.size)
        for (name in names) text(name)
        out.writeInt(map.size)
        for ((k, v) in map) {
            text(k)
            text(v)
        }
    }

    companion object {
        fun read(file: File): Table {
            val b = ByteBuffer.wrap(file.readBytes())
            fun text(): String {
                val bytes = ByteArray(b.getInt())
                b.get(bytes)
                return bytes.decodeToString()
            }
            fun longs(): LongArray {
                val a = LongArray(b.getInt())
                b.asLongBuffer().get(a)
                b.position(b.position() + a.size * 8)
                return a
            }
            fun ranges(): Ranges {
                val starts = longs()
                val values = IntArray(starts.size)
                b.asIntBuffer().get(values)
                b.position(b.position() + values.size * 4)
                return Ranges(starts, values)
            }
            check(b.getInt() == VERSION)
            val entries = b.getInt()
            val v4 = ranges()
            val v6 = ranges()
            val hashes = longs()
            val names = List(b.getInt()) { text() }
            val size = b.getInt()
            val map = HashMap<String, String>(size * 2)
            repeat(size) {
                val key = text()
                map[key] = text()
            }
            return Table(entries, v4, v6, names, hashes, map)
        }
    }
}

/** Range n runs from starts[n] to just before starts[n + 1]. The value -1 marks a gap. */
internal class Ranges(val starts: LongArray, val values: IntArray) {
    fun find(at: Long): Int {
        val i = starts.binarySearch(at)
        val n = if (i >= 0) i else -i - 2
        return if (n < 0) -1 else values[n]
    }

    companion object {
        val EMPTY = Ranges(LongArray(0), IntArray(0))
    }
}

/** Rows must come in ascending order. Rows out of order are skipped. */
internal class RangesBuilder {
    private var starts = LongArray(1024)
    private var values = IntArray(1024)
    private var size = 0
    private var lastStart = 0L
    private var lastEnd = 0L

    fun add(start: Long, end: Long, value: Int) {
        if (end < start || size > 0 && start <= lastStart) return
        if (size > 0 && lastEnd < start - 1) push(lastEnd + 1, -1)
        push(start, value)
        lastStart = start
        lastEnd = end
    }

    private fun push(start: Long, value: Int) {
        if (size > 0 && values[size - 1] == value) return
        if (size == starts.size) {
            starts = starts.copyOf(size * 2)
            values = values.copyOf(size * 2)
        }
        starts[size] = start
        values[size] = value
        size++
    }

    fun build(): Ranges {
        if (size > 0 && lastEnd < Long.MAX_VALUE) push(lastEnd + 1, -1)
        return Ranges(starts.copyOf(size), values.copyOf(size))
    }
}

/** FNV-1a, then the MurmurHash3 finalizer to mix the bits. */
internal fun hash64(text: String): Long {
    var h = -0x340d631b7bdddcdbL
    for (c in text) h = (h xor c.code.toLong()) * 0x100000001b3L
    h = (h xor (h ushr 33)) * -0xae502812aa7333L
    h = (h xor (h ushr 33)) * -0x3b314601e57a13adL
    return h xor (h ushr 33)
}
