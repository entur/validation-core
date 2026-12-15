package no.entur.exposed.paging

import no.entur.exposed.testfixtures.v1.LineItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class FilterableIntIdPropertyTest {
    @Test
    fun `a non-int32 field is rejected, not silently accepted`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                FilterableProperties.builder<LineItem>(LineItem.getDescriptor()).intIdField("description", LineItemTable.lineNumber)
            }

        assertTrue(exception.message!!.contains("int32"))
    }

    @Test
    fun `an int32 field is accepted and its name is the camelCase json name`() {
        val property =
            FilterableProperties
                .builder<LineItem>(LineItem.getDescriptor())
                .intIdField("line_number", LineItemTable.lineNumber)
                .build()
                .byName("lineNumber")

        assertEquals("lineNumber", property.name)
    }

    @Test
    fun `equalCondition accepts an integer id`() {
        val property = intProperty()

        assertNotNull(property.equalCondition("3"))
        assertNotNull(property.equalCondition("-1"))
    }

    @Test
    fun `equalCondition rejects a value that isn't an integer`() {
        val property = intProperty()

        val exception = assertThrows(IllegalArgumentException::class.java) { property.equalCondition("abc") }

        assertTrue(exception.message!!.contains("abc"))
        assertTrue(exception.message!!.contains("integer"))
    }

    @Test
    fun `equalCondition rejects a value that overflows an int`() {
        assertThrows(IllegalArgumentException::class.java) { intProperty().equalCondition("2147483648") }
    }

    @Test
    fun `a filter expression parses through the builder into the same int comparison`() {
        val properties =
            FilterableProperties
                .builder<LineItem>(LineItem.getDescriptor())
                .intIdField("line_number", LineItemTable.lineNumber)
                .build()

        assertNotNull(PagingSupport.parseFilter("lineNumber = 3", properties))
        assertNotNull(PagingSupport.parseFilter("lineNumber = 3 OR lineNumber = 4", properties))
    }

    private fun intProperty() =
        FilterableProperties
            .builder<LineItem>(LineItem.getDescriptor())
            .intIdField("line_number", LineItemTable.lineNumber)
            .build()
            .byName("lineNumber")
}
