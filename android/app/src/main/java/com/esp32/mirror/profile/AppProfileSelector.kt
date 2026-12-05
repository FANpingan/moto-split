package com.esp32.mirror.profile

object AppProfileSelector {
    fun select(
        profiles: List<AppProfile>,
        packageName: String,
        orientation: Int
    ): AppProfile? =
        profiles.filter {
            it.autoApply && it.packageName == packageName &&
                it.orientation == orientation
        }.maxByOrNull { it.lastUpdated } ?: profiles.filter {
            it.autoApply && it.packageName == packageName &&
                it.orientation == 0
        }.maxByOrNull { it.lastUpdated } ?: profiles.filter {
            it.packageName == AppProfile.GLOBAL_PACKAGE &&
                (it.orientation == orientation || it.orientation == 0)
        }.maxByOrNull { it.lastUpdated }
}
