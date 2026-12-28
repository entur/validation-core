package no.entur.xpathrule

import java.io.FilterInputStream
import java.io.InputStream

/** Remembers the last bytes read from a zip archive, where its end record is, without buffering the archive. */
internal class ZipTail(
    source: InputStream,
) : FilterInputStream(source) {
    private val tail = ByteArray(END_RECORD_BYTES + MAX_COMMENT_BYTES)
    private var total = 0L

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        val read = super.read(b, off, len)
        if (read > 0) remember(b, off, read)
        return read
    }

    /** [tail] is a ring: the byte at position n of the source is at n modulo its size. */
    private fun remember(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        val kept = minOf(len, tail.size)
        val from = off + len - kept
        total += len
        val at = ((total - kept) % tail.size).toInt()
        val first = minOf(kept, tail.size - at)
        b.copyInto(tail, at, from, from + first)
        b.copyInto(tail, 0, from + first, from + kept)
    }

    // Skipped bytes would be missing from the tail.
    override fun skip(n: Long): Long = read(ByteArray(n.coerceIn(0, BUFFER_BYTES.toLong()).toInt())).coerceAtLeast(0).toLong()

    override fun markSupported(): Boolean = false

    /** Reads what is left of the source; false when that is more than [maxBytes]. */
    fun readToEnd(maxBytes: Long): Boolean {
        val buffer = ByteArray(BUFFER_BYTES)
        var left = maxBytes
        while (left >= 0) {
            val read = read(buffer)
            if (read < 0) return true
            left -= read
        }
        return false
    }

    /** How many members the archive's end record lists; null without an end record, 0 when it leaves the number to zip64's. */
    fun listedMembers(): Int? {
        val size = minOf(total, tail.size.toLong()).toInt()
        val start = total - size

        fun byte(i: Int) = tail[((start + i) % tail.size).toInt()].toInt() and 0xFF
        val at = (size - END_RECORD_BYTES downTo 0).firstOrNull { i -> END_SIGNATURE.indices.all { byte(i + it) == END_SIGNATURE[it] } }
        val listed = at?.let { byte(it + MEMBERS_OFFSET) or (byte(it + MEMBERS_OFFSET + 1) shl 8) }
        return if (listed == ZIP64_MEMBERS) 0 else listed
    }

    private companion object {
        const val END_RECORD_BYTES = 22
        const val MAX_COMMENT_BYTES = 0xFFFF
        const val MEMBERS_OFFSET = 10
        const val ZIP64_MEMBERS = 0xFFFF
        const val BUFFER_BYTES = 64 * 1024

        /** `PK\u0005\u0006`. */
        val END_SIGNATURE = intArrayOf(0x50, 0x4B, 0x05, 0x06)
    }
}
