package no.entur.exposed.paging

import no.entur.exposed.testfixtures.v1.LineItem
import org.jetbrains.exposed.v1.core.Op
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The parsed condition's correctness can only be checked by running it; see [FilterParserPostgresTest]. */
internal class FilterParserTest {
    @Test
    fun `a negative integer id is accepted unquoted, as a whole value`() {
        val properties = lineItemIntProperties()

        assertNotNull(PagingSupport.parseFilter("lineNumber = -1", properties))
        assertNotNull(PagingSupport.parseFilter("lineNumber=-1", properties))
        assertNotNull(PagingSupport.parseFilter("lineNumber = -2147483648", properties))
        assertNotNull(PagingSupport.parseFilter("lineNumber = -1 OR lineNumber = 2", properties))
        assertNotNull(PagingSupport.parseFilter("(lineNumber = -3)", properties))
    }

    @Test
    fun `a negative integer id reaches the int comparison, not a tokenizer error`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("lineNumber = -1x", lineItemIntProperties())
            }

        assertTrue(exception.message!!.contains("expects an integer id"))
        assertFalse(exception.message!!.contains("unexpected character"))
    }

    @Test
    fun `a lone minus sign that doesn't start a number is still rejected by the tokenizer`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("lineNumber = -", lineItemIntProperties())
            }

        assertTrue(exception.message!!.contains("unexpected character '-'"))
    }

    @Test
    fun `a blank or null filter matches every row`() {
        assertEquals(Op.TRUE, PagingSupport.parseFilter(null, WIDGET_FILTERABLE_PROPERTIES))
        assertEquals(Op.TRUE, PagingSupport.parseFilter("  ", WIDGET_FILTERABLE_PROPERTIES))
    }

    @Test
    fun `an unsupported field is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("bogus = WIDGET_STATUS_ACTIVE", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("bogus"))
    }

    @Test
    fun `an unsupported enum value is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("status = NOT_A_STATUS", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("NOT_A_STATUS"))
    }

    @Test
    fun `a missing comparator is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("status", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("Invalid filter"))
    }

    @Test
    fun `an unmatched opening parenthesis is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("(status = WIDGET_STATUS_ACTIVE", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("Invalid filter"))
    }

    @Test
    fun `trailing input after a complete expression is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("status = WIDGET_STATUS_ACTIVE status = WIDGET_STATUS_ACTIVE", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("Invalid filter"))
    }

    @Test
    fun `a quoted string value is accepted, same as a bare one - no exception either way`() {
        PagingSupport.parseFilter("status = \"WIDGET_STATUS_ACTIVE\"", WIDGET_FILTERABLE_PROPERTIES)
    }

    @Test
    fun `a string field accepts any value, unlike an enum field's fixed set`() {
        // No declared-values check to fail here, unlike "an unsupported enum value is rejected"
        // above - any identifier or quoted string is a well-formed restriction on a string field.
        PagingSupport.parseFilter("name = anything_at_all", WIDGET_FILTERABLE_PROPERTIES)
        PagingSupport.parseFilter("name = \"anything at all\"", WIDGET_FILTERABLE_PROPERTIES)
    }

    @Test
    fun `escaped quotes and backslashes inside a quoted string are accepted`() {
        PagingSupport.parseFilter("name = \"ab\\\"x\"", WIDGET_FILTERABLE_PROPERTIES)
        PagingSupport.parseFilter("name = \"ab\\\\c\"", WIDGET_FILTERABLE_PROPERTIES)
        PagingSupport.parseFilter("name = \"\\\\\\\"\"", WIDGET_FILTERABLE_PROPERTIES)
    }

    @Test
    fun `an unknown escape inside a quoted string is rejected`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("name = \"ab\\nc\"", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("unknown escape '\\n'"))
    }

    @Test
    fun `a quoted string whose closing quote is escaped is unterminated`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                PagingSupport.parseFilter("name = \"ab\\\"", WIDGET_FILTERABLE_PROPERTIES)
            }

        assertTrue(exception.message!!.contains("unterminated string"))
    }

    private fun lineItemIntProperties(): FilterableProperties<LineItem> =
        FilterableProperties
            .builder<LineItem>(LineItem.getDescriptor())
            .intIdField("line_number", LineItemTable.lineNumber)
            .build()
}
