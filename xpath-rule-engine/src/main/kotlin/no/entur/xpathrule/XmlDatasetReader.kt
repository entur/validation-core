package no.entur.xpathrule

import java.io.EOFException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Walks the XML files of a published dataset as streams, never buffering a file or the whole
 * archive in memory.
 *
 * The caps are checked against bytes actually inflated, not the zip's declared sizes, since those
 * are untrusted (streamed zips report -1, and otherwise an attacker can lie) -- this bounds
 * decompression for every member, not just the XML ones, since a zip is read in order. [maxEntries]
 * and [maxMembers] cap separately because an archive of empty members costs nothing from either
 * byte budget. Entry names are never used to open a file, so `../` in one is inert.
 */
class XmlDatasetReader(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxMembers: Int = DEFAULT_MAX_MEMBERS,
    private val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    /**
     * Calls [block] once per XML file in the dataset at [objectName], which is read as a zip
     * archive when it is named `.zip` and as a single XML document otherwise.
     *
     * [block] is given the file's bytes as a stream and may stop reading early; it must not hold
     * on to the stream after it returns. It is also given the file's name, the one a rule's file
     * filter matches: the full path inside the archive, or [objectName] without its path.
     *
     * @throws DatasetTooLargeException when the dataset exceeds a limit.
     * @throws CorruptDatasetException when the archive can't be read.
     */
    fun forEachXmlFile(
        objectName: String,
        stream: InputStream,
        block: (String, InputStream) -> Unit,
    ) {
        if (objectName.endsWith(ZIP_SUFFIX, ignoreCase = true)) {
            forEachZipEntry(stream, block)
        } else {
            val body = BoundedEntryStream(stream, objectName, maxTotalBytes)
            block(objectName.substringAfterLast('/'), body)
            body.drain()
        }
    }

    private fun forEachZipEntry(
        stream: InputStream,
        block: (String, InputStream) -> Unit,
    ) {
        var entries = 0
        var members = 0
        var totalBytes = 0L

        // `use` rather than closeEntry() in a finally: closing the archive on the way out abandons
        // the current member, where closeEntry() would inflate the rest of it first (see below).
        val source = ZipTail(stream)
        ZipInputStream(source).use { zip ->
            while (true) {
                val entry = nextEntry(zip) ?: break
                if (++members > maxMembers) {
                    throw DatasetTooLargeException(
                        "Dataset holds more than $maxMembers entries",
                    )
                }
                val body = BoundedEntryStream(zip, entry.name, maxTotalBytes - totalBytes)
                if (!entry.name.endsWith(XML_SUFFIX, ignoreCase = true)) {
                    // ZipInputStream has to inflate a member before it can reach the next one, so an
                    // unread member is decompression work that must stay bounded -- drained here
                    // rather than left to the implicit closeEntry() in nextEntry().
                    totalBytes += body.drain()
                    continue
                }
                if (++entries > maxEntries) {
                    throw DatasetTooLargeException(
                        "Dataset holds more than $maxEntries XML entries",
                    )
                }
                block(entry.name, body)
                // The caller may stop short, and the archive can't advance past a half-inflated
                // member, so what's left is drained through the same budget here.
                totalBytes += body.drain()
            }
            requireWholeArchive(source, members)
        }
    }

    /**
     * Rejects an archive that stopped early. [ZipInputStream] gives no next entry at the end of an archive, but
     * also for bytes that are no zip and for a header cut short; only a whole archive has an end record, and
     * it lists no more members than were read.
     */
    private fun requireWholeArchive(
        source: ZipTail,
        members: Int,
    ) {
        if (!source.readToEnd(maxTotalBytes)) {
            throw DatasetTooLargeException("Dataset has more than $maxTotalBytes bytes after its last entry")
        }
        val listed = source.listedMembers() ?: throw CorruptDatasetException("Dataset is not a whole zip archive: it has no end record")
        if (listed > members) {
            throw CorruptDatasetException(
                "Dataset is not a readable zip archive: it lists $listed entries, but only $members could be read",
            )
        }
    }

    /**
     * The next member of [zip]. [ZipException] (bad deflate data or header) and [EOFException] (an
     * archive that simply stops) both arrive as [java.io.IOException], which the consumer retries,
     * though neither will read differently next time the same object is fetched.
     */
    private fun nextEntry(zip: ZipInputStream) =
        try {
            zip.nextEntry
        } catch (e: ZipException) {
            throw CorruptDatasetException("Dataset is not a readable zip archive", e)
        } catch (e: EOFException) {
            throw CorruptDatasetException("Dataset ends before the archive does", e)
        }

    /**
     * A view of one archive member, bounded by both the per-file cap and what is left of the
     * dataset-wide budget, whichever runs out first. Each read asks for only what the budgets still
     * allow plus the single byte that proves they were exceeded, so a member that breaches either
     * is abandoned at the cap instead of being inflated in full and then rejected.
     */
    private inner class BoundedEntryStream(
        private val delegate: InputStream,
        private val name: String,
        private val remainingTotal: Long,
    ) : InputStream() {
        private var consumed = 0L
        private var exhausted = false

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) < 0) END_OF_STREAM else single[0].toInt() and BYTE_MASK
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            if (exhausted) return END_OF_STREAM
            val allowed = minOf(maxEntryBytes, remainingTotal) - consumed
            val wanted = minOf(len.toLong(), allowed + 1).toInt()
            val read = readDelegate(b, off, wanted)
            if (read < 0) {
                exhausted = true
                return END_OF_STREAM
            }
            if (consumed + read > maxEntryBytes) {
                throw DatasetTooLargeException(
                    // Entry names are attacker-controlled and this message is logged.
                    "'${name.withoutControlCharacters()}' expands beyond the $maxEntryBytes-byte per-file limit",
                )
            }
            if (consumed + read > remainingTotal) {
                throw DatasetTooLargeException(
                    "Dataset expands to more than $maxTotalBytes bytes",
                )
            }
            consumed += read
            return read
        }

        /**
         * Closing is left to the reader: the underlying stream is the archive, which outlives any
         * one member, and an XML parser handed this stream is entitled to close what it was given.
         */
        override fun close() = Unit

        /** Reads whatever is left of the member, and reports what the member cost in total. */
        fun drain(): Long {
            val buffer = ByteArray(BUFFER_SIZE)
            while (read(buffer, 0, buffer.size) >= 0) {
                // Bytes wanted only for the count the budget keeps.
            }
            return consumed
        }

        private fun readDelegate(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int =
            try {
                delegate.read(b, off, len)
            } catch (e: ZipException) {
                throw CorruptDatasetException("'${name.withoutControlCharacters()}' does not decompress", e)
            } catch (e: EOFException) {
                throw CorruptDatasetException("'${name.withoutControlCharacters()}' ends before its data does", e)
            }
    }

    /** The default limits. */
    companion object {
        /** XML files in a dataset. misharum lists every file on one ValidationProgress record, so this also bounds its size. */
        const val DEFAULT_MAX_ENTRIES = 1_000

        /** Members of any kind in an archive. */
        const val DEFAULT_MAX_MEMBERS = 100_000

        /** Bytes one file may expand to. */
        const val DEFAULT_MAX_ENTRY_BYTES = 512L * 1024 * 1024

        /** Bytes a whole dataset may expand to. */
        const val DEFAULT_MAX_TOTAL_BYTES = 8L * 1024 * 1024 * 1024

        private const val BUFFER_SIZE = 64 * 1024
        private const val END_OF_STREAM = -1
        private const val BYTE_MASK = 0xFF
        private const val ZIP_SUFFIX = ".zip"
        private const val XML_SUFFIX = ".xml"
    }
}

/** Matches control characters and Unicode line breaks, replaced so a file name can't forge a log line. */
private val CONTROL_CHARACTERS = Regex("[\\p{Cc}\\u2028\\u2029]")

private fun String.withoutControlCharacters() = replace(CONTROL_CHARACTERS, "_")
