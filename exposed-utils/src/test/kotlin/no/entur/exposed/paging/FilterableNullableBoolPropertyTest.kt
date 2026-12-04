package no.entur.exposed.paging

import no.entur.exposed.testfixtures.v1.Widget
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class FilterableNullableBoolPropertyTest {
    @Test
    fun `a nullable bool field's equalCondition accepts true, false and null`() {
        val property =
            FilterableProperties
                .builder<Widget>(Widget.getDescriptor())
                .nullableBoolField("active", WidgetTable.active)
                .build()
                .byName("active")

        // No exception - just confirms the condition builds.
        property.equalCondition("true")
        property.equalCondition("false")
        property.equalCondition("null")
    }
}
