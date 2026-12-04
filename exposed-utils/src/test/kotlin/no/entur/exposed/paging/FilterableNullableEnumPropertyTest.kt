package no.entur.exposed.paging

import no.entur.exposed.testfixtures.v1.Widget
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class FilterableNullableEnumPropertyTest {
    @Test
    fun `a non-enum field is rejected, not silently accepted`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                FilterableProperties.builder<Widget>(Widget.getDescriptor()).nullableEnumField("name", WidgetTable.nullableStatus)
            }

        assertTrue(exception.message!!.contains("enum"))
    }

    @Test
    fun `equalCondition accepts a value that's one of the proto enum's own declared labels`() {
        val property =
            FilterableProperties
                .builder<Widget>(Widget.getDescriptor())
                .nullableEnumField("nullable_status", WidgetTable.nullableStatus)
                .build()
                .byName("nullableStatus")

        // No exception - just confirms the condition builds.
        property.equalCondition("WIDGET_STATUS_ACTIVE")
    }

    @Test
    fun `equalCondition rejects a value that isn't one of the proto enum's own declared labels`() {
        val property =
            FilterableProperties
                .builder<Widget>(Widget.getDescriptor())
                .nullableEnumField("nullable_status", WidgetTable.nullableStatus)
                .build()
                .byName("nullableStatus")

        val exception = assertThrows(IllegalArgumentException::class.java) { property.equalCondition("NOT_A_STATUS") }

        assertTrue(exception.message!!.contains("NOT_A_STATUS"))
    }
}
