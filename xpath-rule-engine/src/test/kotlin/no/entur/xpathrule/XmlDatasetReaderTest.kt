package no.entur.xpathrule

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XmlDatasetReaderTest {
    private val reader = XmlDatasetReader()

    @Test
    fun `should yield every xml entry of a zipped dataset in order`() {
        val seen = collect("dataset.zip", zipOf("_common.xml" to "<a/>", "line_1.xml" to "<b/>"))

        assertEquals(listOf("_common.xml", "line_1.xml"), seen.map { it.first })
        assertEquals(listOf("<a/>", "<b/>"), seen.map { it.second })
    }

    @Test
    fun `should skip entries that are not xml`() {
        val seen =
            collect(
                "dataset.zip",
                zipOf("line.xml" to "<a/>", "README.txt" to "hi", "meta.json" to "{}"),
            )

        assertEquals(listOf("line.xml"), seen.map { it.first })
    }

    @Test
    fun `should keep the directory prefix of a nested entry as its reported name`() {
        val seen = collect("dataset.zip", zipOf("netex/line_1.xml" to "<a/>"))

        assertEquals(listOf("netex/line_1.xml"), seen.map { it.first })
    }

    @Test
    fun `should match the zip suffix regardless of case`() {
        val seen = collect("DATASET.ZIP", zipOf("line.XML" to "<a/>"))

        assertEquals(listOf("line.XML"), seen.map { it.first })
    }

    @Test
    fun `should read a non-zip object as a single document named without its path`() {
        val seen = collect("netex/rb_ruter.xml", ByteArrayInputStream("<netex/>".toByteArray()))

        assertEquals(listOf("rb_ruter.xml" to "<netex/>"), seen)
    }

    @Test
    fun `should yield nothing for a dataset with no xml in it`() {
        assertEquals(emptyList<Pair<String, String>>(), collect("dataset.zip", zipOf()))
    }

    @Test
    fun `should refuse a dataset with more xml entries than the cap allows`() {
        val capped = XmlDatasetReader(maxEntries = 2)
        val zip = zipOf("a.xml" to "<a/>", "b.xml" to "<b/>", "c.xml" to "<c/>")

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should accept 1000 xml entries by default and refuse 1001`() {
        val entries = (1..1001).map { "f$it.xml" to "<a/>" }
        var read = 0

        XmlDatasetReader().forEachXmlFile("dataset.zip", zipOf(*entries.take(1000).toTypedArray())) { _, _ -> read++ }
        assertEquals(1000, read)
        assertThrows<DatasetTooLargeException> {
            XmlDatasetReader().forEachXmlFile("dataset.zip", zipOf(*entries.toTypedArray())) { _, _ -> }
        }
    }

    @Test
    fun `should refuse an entry that expands past the per-file cap`() {
        val capped = XmlDatasetReader(maxEntryBytes = 8)

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zipOf("big.xml" to "x".repeat(64))) { _, _ -> }
        }
    }

    @Test
    fun `should refuse a dataset whose entries together expand past the total cap`() {
        val capped = XmlDatasetReader(maxTotalBytes = 12)
        val zip = zipOf("a.xml" to "x".repeat(8), "b.xml" to "x".repeat(8))

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should refuse a bare document that expands past the per-file cap`() {
        val capped = XmlDatasetReader(maxEntryBytes = 4)
        val body = ByteArrayInputStream("x".repeat(64).toByteArray())

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("big.xml", body) { _, _ -> }
        }
    }

    @Test
    fun `should refuse a non-xml entry that expands past the per-file cap`() {
        val capped = XmlDatasetReader(maxEntryBytes = 8)
        val zip = zipOf("line.xml" to "<a/>", "bomb.bin" to "x".repeat(64))

        // Skipping the member still costs the inflation, so the cap has to apply to it too.
        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should count non-xml entries toward the total cap`() {
        val capped = XmlDatasetReader(maxTotalBytes = 12)
        val zip = zipOf("notes.txt" to "x".repeat(16), "line.xml" to "<a/>")

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should refuse an archive with more members than the cap allows`() {
        val capped = XmlDatasetReader(maxMembers = 2)
        // Empty non-xml members inflate to nothing and are never validated, so neither the byte
        // caps nor the xml-entry cap sees them; only the member cap bounds walking their headers.
        val zip = zipOf("a.txt" to "", "b.txt" to "", "c.txt" to "")

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should count non-xml members against the member cap but not the xml entry cap`() {
        val capped = XmlDatasetReader(maxEntries = 1, maxMembers = 3)
        val seen = mutableListOf<String>()

        capped.forEachXmlFile(
            "dataset.zip",
            zipOf("notes.txt" to "hi", "meta.json" to "{}", "line.xml" to "<a/>"),
        ) { name, _ -> seen += name }

        assertEquals(listOf("line.xml"), seen)
    }

    @Test
    fun `should not read past the cap by more than the byte that proves it`() {
        val capped = XmlDatasetReader(maxEntryBytes = 10)
        val source = CountingInputStream(ByteArrayInputStream(ByteArray(64 * 1024)))

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("big.xml", source) { _, _ -> }
        }

        // Nothing is inflated here, so bytes pulled are bytes produced: a full-buffer read would
        // have taken 64 KiB to reject a 10-byte budget.
        assertEquals(11L, source.read)
    }

    @Test
    fun `should cap a directory entry that carries a payload`() {
        val capped = XmlDatasetReader(maxEntryBytes = 8)
        val zip = zipOf("line.xml" to "<a/>", "netex/" to "x".repeat(64))

        // A directory entry is skipped, but skipping it means inflating whatever is hung off it,
        // so it has to be drained through the caps like any other member.
        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, _ -> }
        }
    }

    @Test
    fun `should count a bare document toward the total cap`() {
        val capped = XmlDatasetReader(maxEntryBytes = 64, maxTotalBytes = 8)
        val body = ByteArrayInputStream("x".repeat(32).toByteArray())

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("big.xml", body) { _, _ -> }
        }
    }

    @Test
    fun `should abandon an entry at the total cap instead of inflating all of it first`() {
        val capped = XmlDatasetReader(maxEntryBytes = 64L * 1024 * 1024, maxTotalBytes = 1024)
        val compressed = zipOf("big.xml" to "x".repeat(8 * 1024 * 1024)).readBytes()
        val source = CountingInputStream(ByteArrayInputStream(compressed))

        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", source) { _, _ -> }
        }

        // The per-file allowance is far larger than the total budget here, so an entry rejected
        // only after it had been inflated in full would have pulled the whole archive first.
        assertTrue(
            source.read < compressed.size / 2,
            "read ${source.read} of ${compressed.size} compressed bytes before giving up",
        )
    }

    @Test
    fun `should reject an archive whose entry data does not decompress`() {
        val whole = zipOf("line.xml" to incompressible()).readBytes()
        // Well past the 30-byte local header and the entry name, so this lands in the deflate
        // stream itself rather than in the framing around it.
        (PAYLOAD_OFFSET until PAYLOAD_OFFSET + 32).forEach { whole[it] = whole[it].toInt().inv().toByte() }

        assertThrows<CorruptDatasetException> {
            reader.forEachXmlFile("dataset.zip", ByteArrayInputStream(whole)) { _, body ->
                body.readBytes()
            }
        }
    }

    @Test
    fun `should reject an archive that ends mid-entry`() {
        val whole = zipOf("line.xml" to incompressible()).readBytes()
        val truncated = ByteArrayInputStream(whole.copyOf(whole.size / 2))

        assertThrows<CorruptDatasetException> {
            reader.forEachXmlFile("dataset.zip", truncated) { _, body -> body.readBytes() }
        }
    }

    @Test
    fun `should reject a zip that is not an archive instead of reading it as an empty dataset`() {
        for (body in listOf("", "not a zip", "x".repeat(100_000))) {
            assertThrows<CorruptDatasetException> { collect("dataset.zip", body.byteInputStream()) }
        }
    }

    @Test
    fun `should reject an archive cut off in the header of any member`() {
        val whole = zipOf("first.xml" to "<a/>", "second.xml" to "<b/>").readBytes()
        val headers = whole.indices.filter { i -> whole.startsWith(LOCAL_HEADER, i) }

        assertEquals(2, headers.size)
        for (header in headers) {
            assertThrows<CorruptDatasetException> { collect("dataset.zip", ByteArrayInputStream(whole.copyOf(header + 10))) }
        }
    }

    @Test
    fun `should reject an archive whose later member has a damaged header`() {
        val whole = zipOf("first.xml" to "<a/>", "second.xml" to "<b/>").readBytes()
        whole[whole.indices.last { i -> whole.startsWith(LOCAL_HEADER, i) }] = 0

        assertThrows<CorruptDatasetException> { collect("dataset.zip", ByteArrayInputStream(whole)) }
    }

    @Test
    fun `should accept an archive with a comment after its end record`() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.setComment("c".repeat(60_000))
            zip.putNextEntry(ZipEntry("line.xml"))
            zip.write("<a/>".toByteArray())
            zip.closeEntry()
        }

        assertEquals(listOf("line.xml" to "<a/>"), collect("dataset.zip", ByteArrayInputStream(bytes.toByteArray())))
    }

    @Test
    fun `should accept an archive with more members than its end record can count`() {
        val zip = zipOf(*Array(66_000) { "$it.txt" to "" }, "line.xml" to "<a/>")

        assertEquals(listOf("line.xml" to "<a/>"), collect("dataset.zip", zip))
    }

    @Test
    fun `should reject an archive cut off after a zip stored inside it`() {
        val inner = zipOf("inner.xml" to "<a/>").readBytes()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val stored =
                ZipEntry("inner.zip").apply {
                    method = ZipEntry.STORED
                    size = inner.size.toLong()
                    crc = CRC32().apply { update(inner) }.value
                }
            zip.putNextEntry(stored)
            zip.write(inner)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("line.xml"))
            zip.write("<b/>".toByteArray())
            zip.closeEntry()
        }
        val whole = bytes.toByteArray()
        val lineHeader = whole.indices.last { i -> whole.startsWith(LOCAL_HEADER, i) }

        assertEquals(listOf("line.xml" to "<b/>"), collect("dataset.zip", ByteArrayInputStream(whole)))
        for (end in listOf(lineHeader, lineHeader + 10)) {
            assertThrows<CorruptDatasetException> { collect("dataset.zip", ByteArrayInputStream(whole.copyOf(end))) }
        }
    }

    @Test
    fun `should reject a damaged header in an archive with more members than its end record can count`() {
        val whole = zipOf(*Array(66_000) { "$it.txt" to "" }, "line.xml" to "<a/>").readBytes()
        val headers = whole.indices.filter { i -> whole.startsWith(LOCAL_HEADER, i) }

        // Early, and past the 65,535 members the ordinary end record can count.
        for (damaged in listOf(100, 65_800)) {
            val archive = whole.copyOf().also { it[headers[damaged]] = 0 }

            assertThrows<CorruptDatasetException> { collect("dataset.zip", ByteArrayInputStream(archive)) }
        }
    }

    private fun ByteArray.startsWith(
        prefix: ByteArray,
        offset: Int,
    ) = offset + prefix.size <= size && prefix.indices.all { this[offset + it] == prefix[it] }

    @Test
    fun `should reach later entries when the caller stops reading one early`() {
        val seen = mutableListOf<String>()
        val zip = zipOf("first.xml" to "x".repeat(8 * 1024), "second.xml" to "<b/>")

        reader.forEachXmlFile("dataset.zip", zip) { name, body ->
            seen += name
            // What the validator does when it has seen errors enough to reach a verdict.
            body.read()
        }

        assertEquals(listOf("first.xml", "second.xml"), seen)
    }

    @Test
    fun `should count what the caller left unread toward the total cap`() {
        val capped = XmlDatasetReader(maxTotalBytes = 12)
        val zip = zipOf("a.xml" to "x".repeat(16), "b.xml" to "<b/>")

        // Abandoning the entry does not make its bytes free: the archive cannot be advanced past
        // them without inflating them.
        assertThrows<DatasetTooLargeException> {
            capped.forEachXmlFile("dataset.zip", zip) { _, body -> body.read() }
        }
    }

    @Test
    fun `should survive a caller that closes the stream it was handed`() {
        val seen = mutableListOf<String>()
        val zip = zipOf("first.xml" to "<a/>", "second.xml" to "<b/>")

        // An XML parser is entitled to close what it was given; the archive has to outlive it.
        reader.forEachXmlFile("dataset.zip", zip) { name, body ->
            seen += name
            body.close()
        }

        assertEquals(listOf("first.xml", "second.xml"), seen)
    }

    private class CountingInputStream(
        private val delegate: InputStream,
    ) : InputStream() {
        var read = 0L
            private set

        override fun read(): Int = delegate.read().also { if (it >= 0) read++ }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = delegate.read(b, off, len).also { if (it > 0) read += it }
    }

    private fun collect(
        objectName: String,
        stream: InputStream,
    ): List<Pair<String, String>> {
        val seen = mutableListOf<Pair<String, String>>()
        reader.forEachXmlFile(objectName, stream) { name, body -> seen += name to String(body.readBytes()) }
        return seen
    }

    /** A body the deflater cannot shrink, so the archive has a payload worth corrupting. */
    private fun incompressible(): String {
        val random = Random(SEED)
        return (0 until 4096).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
    }

    private fun zipOf(vararg entries: Pair<String, String>): InputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return ByteArrayInputStream(bytes.toByteArray())
    }

    private companion object {
        /** Past the 30-byte local file header plus the entry name. */
        const val PAYLOAD_OFFSET = 64
        val LOCAL_HEADER = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        const val SEED = 20260916L
        const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}
