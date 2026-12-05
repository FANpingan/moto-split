package com.esp32.mirror.viewport

import org.json.JSONObject

data class ViewportRegion(
    val normalizedCenterX: Float,
    val normalizedCenterY: Float,
    val normalizedWidth: Float,
    val normalizedHeight: Float,
    val enabled: Boolean = true
) {
    fun normalized(): ViewportRegion {
        val width = normalizedWidth.coerceIn(MIN_SIZE, 1.0f)
        val height = normalizedHeight.coerceIn(MIN_SIZE, 1.0f)
        return copy(
            normalizedCenterX = normalizedCenterX.coerceIn(
                width * 0.5f,
                1.0f - width * 0.5f
            ),
            normalizedCenterY = normalizedCenterY.coerceIn(
                height * 0.5f,
                1.0f - height * 0.5f
            ),
            normalizedWidth = width,
            normalizedHeight = height
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("x", normalizedCenterX.toDouble())
        .put("y", normalizedCenterY.toDouble())
        .put("w", normalizedWidth.toDouble())
        .put("h", normalizedHeight.toDouble())
        .put("enabled", enabled)

    companion object {
        private const val MIN_SIZE = 0.02f

        fun fromJson(json: JSONObject): ViewportRegion {
            return ViewportRegion(
                normalizedCenterX = json.optDouble("x", 0.5).toFloat(),
                normalizedCenterY = json.optDouble("y", 0.5).toFloat(),
                normalizedWidth = json.optDouble("w", 0.7).toFloat(),
                normalizedHeight = json.optDouble("h", 0.7).toFloat(),
                enabled = json.optBoolean("enabled", true)
            ).normalized()
        }

        fun singleDefault() = ViewportRegion(0.5f, 0.5f, 0.7f, 0.7f)

        fun topDefault() = ViewportRegion(0.5f, 0.25f, 0.9f, 0.28f)

        fun bottomDefault() = ViewportRegion(0.5f, 0.75f, 0.9f, 0.28f)
    }
}
