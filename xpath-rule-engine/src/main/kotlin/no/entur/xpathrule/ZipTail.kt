package no.entur.xpathrule

import java.io.FilterInputStream
import java.io.InputStream

/** Remembers the last bytes read from a zip archive, where its end record is, without buffering the archive. */
internal class ZipTail(
    source: InputStream,
) : FilterInputStream(source) {
    private val tail = ByteArray(ZIP64_END_RECORD_BYTES + ZIP64_LOCATOR_BYTES + END_RECORD_BYTES + MAX_COMMENT_BYTES)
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

    /**
     * How many members the archive's end record lists; null without one. A record counts only when it ends
     * the archive and its central directory lies right before it, counted from the start of the archive: a
     * zip stored inside this one has an end record too, and an archive cut off after it must not pass.
     */
    fun listedMembers(): Long? =
        (total - END_RECORD_BYTES downTo tailStart).firstNotNullOfOrNull { at ->
            if (uint32(at) == END_SIGNATURE && at + END_RECORD_BYTES + uint16(at + 20) == total) membersOf(at) else null
        }

    private fun membersOf(endRecord: Long): Long? {
        val zip64 = zip64EndRecord(endRecord)
        return if (zip64 != null) {
            uint64(zip64 + 32).takeIf { uint64(zip64 + 48) + uint64(zip64 + 40) == zip64 }
        } else {
            uint16(endRecord + 10).toLong().takeIf { uint32(endRecord + 16) + uint32(endRecord + 12) == endRecord }
        }
    }

    /** Where the zip64 end record is, which holds the numbers too large for the ordinary one; null when there is none. */
    private fun zip64EndRecord(endRecord: Long): Long? {
        val locator = endRecord - ZIP64_LOCATOR_BYTES
        if (locator < tailStart || uint32(locator) != ZIP64_LOCATOR_SIGNATURE) return null
        return uint64(locator + 8).takeIf { it in tailStart..locator - ZIP64_END_RECORD_BYTES && uint32(it) == ZIP64_END_SIGNATURE }
    }

    private val tailStart get() = maxOf(0, total - tail.size)

    private fun uint16(at: Long): Int = byte(at) or (byte(at + 1) shl 8)

    private fun uint32(at: Long): Long = uint16(at).toLong() or (uint16(at + 2).toLong() shl 16)

    private fun uint64(at: Long): Long = uint32(at) or (uint32(at + 4) shl 32)

    private fun byte(at: Long): Int = tail[(at % tail.size).toInt()].toInt() and 0xFF

    private companion object {
        const val END_RECORD_BYTES = 22
        const val MAX_COMMENT_BYTES = 0xFFFF
        const val ZIP64_LOCATOR_BYTES = 20
        const val ZIP64_END_RECORD_BYTES = 56
        const val BUFFER_BYTES = 64 * 1024

        /** `PK\u0005\u0006`, little-endian as all numbers in a zip. */
        const val END_SIGNATURE = 0x06054B50L

        /** `PK\u0006\u0007`. */
        const val ZIP64_LOCATOR_SIGNATURE = 0x07064B50L

        /** `PK\u0006\u0006`. */
        const val ZIP64_END_SIGNATURE = 0x06064B50L
    }
}
