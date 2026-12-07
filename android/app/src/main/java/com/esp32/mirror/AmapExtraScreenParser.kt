package com.esp32.mirror

import org.json.JSONObject

data class AmapExtraScreenMessage(
    val title: String,
    val content: String,
    val templateContent: String,
    val iconResourceId: Int?,
    val notificationIndex: Int?,
    val maneuver: Int
)

/**
 * High德 publishes its ride/walk "extra screen" card as a normal foreground
 * notification whose extras contain a res_id JSON object. This is separate
 * from AUTONAVI_STANDARD_BROADCAST_SEND and remains present in newer releases.
 */
object AmapExtraScreenParser {
    const val EXTRA_RES_ID = "res_id"
    const val EXTRA_NOTIFICATION_INDEX = "notification_index"

    private val maneuverByIconResource = mapOf(
        2131232377 to NavigationUpdate.DIRECTION_LEFT,
        2131232378 to NavigationUpdate.DIRECTION_RIGHT,
        2131232372 to NavigationUpdate.DIRECTION_SLIGHT_LEFT,
        2131232373 to NavigationUpdate.DIRECTION_SLIGHT_RIGHT,
        2131232426 to NavigationUpdate.DIRECTION_UTURN,
        2131232370 to NavigationUpdate.DIRECTION_STRAIGHT
    )

    fun parse(
        resId: String?,
        notificationIndex: Int? = null
    ): AmapExtraScreenMessage? {
        val text = resId?.trim().orEmpty()
        if (text.isEmpty()) return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val templateContent = json.optString("templateContent")
            .trim()
        if (templateContent.isEmpty()) return null

        val lines = templateContent.lines()
            .map(String::trim)
            .filter(String::isNotEmpty)
        val title = lines.firstOrNull().orEmpty()
        val content = lines.drop(1).joinToString(" ")
        val icon = json.optJSONObject("templateIcon")
        val iconResourceId = icon?.optInt("mInt1")
            ?.takeIf { it > 0 }
        val maneuver = iconResourceId
            ?.let(maneuverByIconResource::get)
            ?: NavigationUpdate.DIRECTION_UNKNOWN
        return AmapExtraScreenMessage(
            title = title.take(160),
            content = content.take(800),
            templateContent = templateContent.take(960),
            iconResourceId = iconResourceId,
            notificationIndex = notificationIndex,
            maneuver = maneuver
        )
    }
}
