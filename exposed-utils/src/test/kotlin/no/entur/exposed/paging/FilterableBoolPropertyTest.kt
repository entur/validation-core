package no.entur.exposed.paging

import no.entur.exposed.testfixtures.v1.Widget
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class FilterableBoolPropertyTest {
    @Test
    fun `a non-bool field is rejected, not silently accepted`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                FilterableProperties.builder<Widget>(Widget.getDescriptor()).boolField("status", WidgetTable.enabled)
            }

        assertTrue(exception.message!!.contains("bool"))
    }

    @Test
    fun `equalCondition accepts true and false`() {
        val property =
            FilterableProperties
                .builder<Widget>(Widget.getDescriptor())
                .boolField("enabled", WidgetTable.enabled)
                .build()
                .byName("enabled")

        // No exception - just confirms the condition builds.
        property.equalCondition("true")
        property.equalCondition("false")
    }

    @Test
    fun `equalCondition rejects anything that isn't true or false`() {
        val property =
            FilterableProperties
                .builder<Widget>(Widget.getDescriptor())
                .boolField("enabled", WidgetTable.enabled)
                .build()
                .byName("enabled")

        val exception = assertThrows(IllegalArgumentException::class.java) { property.equalCondition("yes") }

        assertTrue(exception.message!!.contains("yes"))
    }
}
