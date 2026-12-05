package com.esp32.mirror.profile

import android.content.Context
import org.json.JSONArray
import java.util.UUID

class AppProfileRepository(context: Context) {
    companion object {
        private const val PREFS = "smart_viewport"
        private const val PROFILES = "profiles_json"
        private const val SMART_ENABLED = "smart_enabled"
        private const val AUTO_APPLY = "auto_apply"
        private const val MANUAL_LOCK = "manual_lock"
        private const val LAST_PACKAGE = "last_package"
        private const val LAST_ORIENTATION = "last_orientation"
        private const val ACTIVE_PROFILE = "active_profile"
    }

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    fun listProfiles(): List<AppProfile> = synchronized(lock) {
        val raw = prefs.getString(PROFILES, null)
        if (raw.isNullOrBlank()) {
            return@synchronized listOf(AppProfile.globalDefault())
        }
        try {
            val array = JSONArray(raw)
            val profiles = buildList {
                for (index in 0 until array.length()) {
                    add(AppProfile.fromJson(array.getJSONObject(index)))
                }
            }
            val globals = profiles.filter {
                it.packageName == AppProfile.GLOBAL_PACKAGE
            }
            val selectedGlobal = globals.maxByOrNull { it.lastUpdated }
                ?: AppProfile.globalDefault()
            profiles.filter {
                it.packageName != AppProfile.GLOBAL_PACKAGE
            } + selectedGlobal
        } catch (_: Exception) {
            listOf(AppProfile.globalDefault())
        }
    }

    fun save(profile: AppProfile): AppProfile {
        synchronized(lock) {
            val updated = profile.copy(lastUpdated = System.currentTimeMillis())
            val profiles = listProfiles().toMutableList()
            val index = profiles.indexOfFirst { it.profileId == updated.profileId }
            if (index >= 0) profiles[index] = updated else profiles += updated
            writeProfiles(profiles)
            prefs.edit().putString(ACTIVE_PROFILE, updated.profileId).apply()
            return updated
        }
    }

    fun duplicate(profileId: String, newName: String): AppProfile? =
        synchronized(lock) {
            val source = listProfiles().firstOrNull { it.profileId == profileId }
                ?: return@synchronized null
            save(
                source.copy(
                    profileId = UUID.randomUUID().toString(),
                    profileName = newName,
                    lastUpdated = System.currentTimeMillis()
                )
            )
        }

    fun rename(profileId: String, newName: String): AppProfile? {
        val profile = listProfiles().firstOrNull { it.profileId == profileId }
            ?: return null
        return save(profile.copy(profileName = newName))
    }

    fun delete(profileId: String): Boolean = synchronized(lock) {
        val profile = listProfiles().firstOrNull { it.profileId == profileId }
            ?: return@synchronized false
        if (profile.packageName == AppProfile.GLOBAL_PACKAGE) return@synchronized false
        writeProfiles(listProfiles().filterNot { it.profileId == profileId })
        if (activeProfileId() == profileId) {
            prefs.edit().remove(ACTIVE_PROFILE).apply()
        }
        true
    }

    fun findFor(packageName: String, orientation: Int): AppProfile? {
        return AppProfileSelector.select(
            listProfiles(),
            packageName,
            orientation
        )
    }

    fun globalDefault(): AppProfile =
        listProfiles().firstOrNull {
            it.packageName == AppProfile.GLOBAL_PACKAGE
        } ?: AppProfile.globalDefault()

    fun isSmartEnabled(): Boolean = prefs.getBoolean(SMART_ENABLED, false)

    fun setSmartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(SMART_ENABLED, enabled).apply()
    }

    fun isAutoApplyEnabled(): Boolean = prefs.getBoolean(AUTO_APPLY, false)

    fun setAutoApplyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(AUTO_APPLY, enabled).apply()
    }

    fun isManualLocked(): Boolean = prefs.getBoolean(MANUAL_LOCK, false)

    fun setManualLocked(locked: Boolean) {
        prefs.edit().putBoolean(MANUAL_LOCK, locked).apply()
    }

    fun lastForegroundPackage(): String =
        prefs.getString(LAST_PACKAGE, "").orEmpty()

    fun lastForegroundOrientation(): Int =
        prefs.getInt(LAST_ORIENTATION, 0)

    fun setLastForegroundPackage(packageName: String, orientation: Int = 0) {
        prefs.edit()
            .putString(LAST_PACKAGE, packageName)
            .putInt(LAST_ORIENTATION, orientation)
            .apply()
    }

    fun activeProfile(): AppProfile? {
        val activeId = activeProfileId() ?: return null
        return listProfiles().firstOrNull { it.profileId == activeId }
    }

    fun activeProfileId(): String? = prefs.getString(ACTIVE_PROFILE, null)

    fun setActiveProfile(profileId: String?) {
        prefs.edit().apply {
            if (profileId == null) remove(ACTIVE_PROFILE)
            else putString(ACTIVE_PROFILE, profileId)
        }.apply()
    }

    private fun writeProfiles(profiles: List<AppProfile>) {
        val array = JSONArray()
        profiles.forEach { array.put(it.toJson()) }
        prefs.edit().putString(PROFILES, array.toString()).apply()
    }
}
