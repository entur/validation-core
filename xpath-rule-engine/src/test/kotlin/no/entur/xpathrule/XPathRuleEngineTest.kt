package no.entur.xpathrule

import no.entur.validation.proto.v1.Cardinality
import no.entur.validation.proto.v1.XPathRule
import no.entur.validation.proto.v1.xPathRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.xml.sax.SAXParseException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PrintStream

class XPathRuleEngineTest {
    private val engine = XPathRuleEngine()

    private val netex =
        """
        <PublicationDelivery xmlns="http://www.netex.org.uk/netex">
          <dataObjects>
            <ServiceFrame id="a"><validityConditions/></ServiceFrame>
            <ServiceFrame id="b"/>
          </dataObjects>
        </PublicationDelivery>
        """.trimIndent()

    @Test
    fun `should match elements of a default-namespaced document by their plain names`() {
        assertTrue(satisfied("//ServiceFrame", Cardinality.EXACTLY_TWO))
    }

    @Test
    fun `should check each cardinality against the number of matches`() {
        assertTrue(satisfied("//ServiceFrame[validityConditions]", Cardinality.EXACTLY_ONE))
        assertTrue(satisfied("//ServiceFrame", Cardinality.AT_LEAST_ONE))
        assertTrue(satisfied("//SiteFrame", Cardinality.NONE))
        assertFalse(satisfied("//SiteFrame", Cardinality.AT_LEAST_ONE))
        assertFalse(satisfied("//ServiceFrame", Cardinality.EXACTLY_ONE))
        assertFalse(satisfied("//ServiceFrame", Cardinality.NONE))
    }

    @Test
    fun `should apply a rule to every file when it has no file filter and to matching names when it has`() {
        val unfiltered = engine.compile(rule("//a", Cardinality.NONE))
        val filtered = engine.compile(rule("//a", Cardinality.NONE, fileFilter = "line_.*\\.xml"))

        assertTrue(unfiltered.appliesTo("anything.xml"))
        assertTrue(filtered.appliesTo("line_1.xml"))
        assertFalse(filtered.appliesTo("_common.xml"))
        assertFalse(filtered.appliesTo("my_line_1.xml"))
    }

    @Test
    fun `should apply a rule to every file when its file filter is blank`() {
        val blank = engine.compile(rule("//a", Cardinality.NONE, fileFilter = "  "))
        val empty = engine.compile(rule("//a", Cardinality.NONE, fileFilter = ""))

        assertTrue(blank.appliesTo("_common.xml"))
        assertTrue(empty.appliesTo("line_1.xml"))
    }

    @Test
    fun `should refuse a rule it cannot run, saying why`() {
        val invalid =
            mapOf(
                rule("//[", Cardinality.NONE) to "it has an invalid expression",
                rule("//a", Cardinality.CARDINALITY_UNSPECIFIED) to "it has no usable cardinality",
                rule("//a", Cardinality.NONE, fileFilter = "(") to "it has an invalid file_filter",
            )

        for ((rule, reason) in invalid) {
            assertEquals(reason, assertThrows<InvalidXPathRuleException> { engine.compile(rule) }.message)
        }
    }

    @Test
    fun `should not fail on an expression that returns something other than nodes`() {
        val compiled = engine.compile(rule("count(//ServiceFrame)", Cardinality.EXACTLY_TWO))

        assertEquals(XPathCheck.UNUSABLE, compiled.check(engine.parse(netex.byteInputStream())))
        assertTrue(compiled.unusable)
        assertNotNull(compiled.unusableCause)
        assertTrue(compiled.acceptsFile("any.xml"))
        assertFalse(compiled.appliesTo("any.xml"))
    }

    @Test
    fun `should refuse a document that is not well-formed`() {
        assertThrows<SAXParseException> { engine.parse("<a>".byteInputStream()) }
    }

    @Test
    fun `should refuse a document in an encoding it cannot read as one that is not well-formed`() {
        assertThrows<SAXParseException> { engine.parse("""<?xml version="1.0" encoding="bogus"?><a/>""".byteInputStream()) }
        assertThrows<SAXParseException> {
            engine.parse(
                byteArrayOf(*"<a>".toByteArray(), 0xFF.toByte(), *"</a>".toByteArray()).inputStream(),
            )
        }
    }

    @Test
    fun `should pass on a failure to read the stream as it is`() {
        val failing =
            object : InputStream() {
                override fun read(): Int = throw IOException("connection reset")
            }

        assertEquals("connection reset", assertThrows<IOException> { engine.parse(failing) }.message)
    }

    @Test
    fun `should print nothing for a document that is not well-formed`() {
        val stderr = System.err
        val printed = ByteArrayOutputStream()
        System.setErr(PrintStream(printed))
        try {
            assertThrows<SAXParseException> { engine.parse("<a>".byteInputStream()) }
        } finally {
            System.setErr(stderr)
        }

        assertEquals("", printed.toString())
    }

    @Test
    fun `should refuse a document with a doctype, so external entities are never resolved`() {
        assertThrows<SAXParseException> {
            engine.parse("""<!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><a>&x;</a>""".byteInputStream())
        }
    }

    private fun satisfied(
        expression: String,
        cardinality: Cardinality,
    ): Boolean = engine.compile(rule(expression, cardinality)).check(engine.parse(netex.byteInputStream())) == XPathCheck.SATISFIED

    private fun rule(
        expression: String,
        cardinality: Cardinality,
        fileFilter: String? = null,
    ): XPathRule =
        xPathRule {
            message = "m"
            xpathExpression = expression
            this.cardinality = cardinality
            if (fileFilter != null) this.fileFilter = fileFilter
        }
}
