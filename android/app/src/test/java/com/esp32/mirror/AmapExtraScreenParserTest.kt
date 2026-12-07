package com.esp32.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmapExtraScreenParserTest {
    @Test
    fun parsesExtraScreenTitleContentAndManeuver() {
        val resId = """
            {
              "templateIcon": {
                "mInt1": 2131232377,
                "mInt2": 0,
                "mString1": "com.autonavi.minimap",
                "type": 2
              },
              "templateContent": "吴中路\n左转 300米，进入无名道路"
            }
        """.trimIndent()

        val parsed = AmapExtraScreenParser.parse(resId, 0)

        requireNotNull(parsed)
        assertEquals("吴中路", parsed.title)
        assertEquals("左转 300米，进入无名道路", parsed.content)
        assertEquals(2131232377, parsed.iconResourceId)
        assertEquals(0, parsed.notificationIndex)
        assertEquals(
            NavigationUpdate.DIRECTION_LEFT,
            parsed.maneuver
        )
    }

    @Test
    fun parsesTextEvenWhenIconIsUnknown() {
        val parsed = AmapExtraScreenParser.parse(
            """{"templateIcon":{"mInt1":999},"templateContent":"高新二路\n右转 80米"}"""
        )

        requireNotNull(parsed)
        assertEquals("高新二路", parsed.title)
        assertEquals("右转 80米", parsed.content)
        assertEquals(
            NavigationUpdate.DIRECTION_UNKNOWN,
            parsed.maneuver
        )
    }

    @Test
    fun rejectsMissingOrInvalidPayload() {
        assertNull(AmapExtraScreenParser.parse(null))
        assertNull(AmapExtraScreenParser.parse(""))
        assertNull(AmapExtraScreenParser.parse("not json"))
        assertNull(AmapExtraScreenParser.parse("""{"templateIcon":{}}"""))
    }
}
