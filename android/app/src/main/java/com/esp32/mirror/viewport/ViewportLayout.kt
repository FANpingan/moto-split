package com.esp32.mirror.viewport

import org.json.JSONObject

enum class ViewportMode {
    LEGACY,
    SINGLE,
    SPLIT_HORIZONTAL
}

enum class ViewportMask {
    CIRCLE,
    SQUARE
}

data class ViewportLayout(
    val mode: ViewportMode = ViewportMode.SINGLE,
    val singleRegion: ViewportRegion = ViewportRegion.singleDefault(),
    val topRegion: ViewportRegion = ViewportRegion.topDefault(),
    val bottomRegion: ViewportRegion = ViewportRegion.bottomDefault(),
    val touchEnabled: Boolean = true,
    val mask: ViewportMask = ViewportMask.CIRCLE
) {
    fun sanitized(): ViewportLayout = copy(
        singleRegion = singleRegion.normalized(),
        topRegion = topRegion.normalized(),
        bottomRegion = bottomRegion.normalized()
    )

    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.name)
        .put("single", singleRegion.toJson())
        .put("top", topRegion.toJson())
        .put("bottom", bottomRegion.toJson())
        .put("touch", touchEnabled)
        .put("mask", mask.name)

    companion object {
        fun legacyDefault() = ViewportLayout(mode = ViewportMode.LEGACY)

        fun fromJson(json: JSONObject): ViewportLayout {
            val mode = runCatching {
                ViewportMode.valueOf(json.optString("mode", ViewportMode.SINGLE.name))
            }.getOrDefault(ViewportMode.SINGLE)
            return ViewportLayout(
                mode = mode,
                singleRegion = json.optJSONObject("single")
                    ?.let(ViewportRegion::fromJson)
                    ?: ViewportRegion.singleDefault(),
                topRegion = json.optJSONObject("top")
                    ?.let(ViewportRegion::fromJson)
                    ?: ViewportRegion.topDefault(),
                bottomRegion = json.optJSONObject("bottom")
                    ?.let(ViewportRegion::fromJson)
                    ?: ViewportRegion.bottomDefault(),
                touchEnabled = json.optBoolean("touch", true),
                mask = runCatching {
                    ViewportMask.valueOf(
                        json.optString("mask", ViewportMask.CIRCLE.name)
                    )
                }.getOrDefault(ViewportMask.CIRCLE)
            ).sanitized()
        }
    }
}

data class ViewportLayoutSnapshot(
    val version: Int,
    val layout: ViewportLayout
)
