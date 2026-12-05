package com.esp32.mirror.profile

import com.esp32.mirror.viewport.ViewportLayout
import org.json.JSONObject
import java.util.UUID

data class AppProfile(
    val profileId: String = UUID.randomUUID().toString(),
    val profileName: String,
    val packageName: String,
    val orientation: Int,
    val layout: ViewportLayout,
    val autoApply: Boolean = true,
    val lastUpdated: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", profileId)
        .put("name", profileName)
        .put("package", packageName)
        .put("orientation", orientation)
        .put("layout", layout.toJson())
        .put("auto", autoApply)
        .put("updated", lastUpdated)

    companion object {
        const val GLOBAL_PACKAGE = "*"

        fun fromJson(json: JSONObject): AppProfile {
            return AppProfile(
                profileId = json.optString("id", UUID.randomUUID().toString()),
                profileName = json.optString("name", "未命名配置"),
                packageName = json.optString("package", GLOBAL_PACKAGE),
                orientation = json.optInt("orientation", 0),
                layout = json.optJSONObject("layout")
                    ?.let(ViewportLayout::fromJson)
                    ?: ViewportLayout(),
                autoApply = json.optBoolean("auto", true),
                lastUpdated = json.optLong("updated", System.currentTimeMillis())
            )
        }

        fun globalDefault(): AppProfile = AppProfile(
            profileName = "全局默认",
            packageName = GLOBAL_PACKAGE,
            orientation = 0,
            layout = ViewportLayout()
        )
    }
}
