package com.nowbar.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CityOption(
    val key: String,
    val name: String,
    val lat: Double,
    val lon: Double
)

data class PrefsSnapshot(
    val enabled: Boolean = true,
    val showOnLockScreen: Boolean = true,
    val showWhileUnlocked: Boolean = true,
    val showDailyBrief: Boolean = true,
    val showMessages: Boolean = true,
    val demoMode: Boolean = false,
    val allOngoingNotifications: Boolean = false,
    val lockScreenBottomOffsetDp: Int = 165,
    val unlockedTopOffsetDp: Int = 44,
    val cityKey: String = "cairo"
)

object NowBarPrefs {
    private const val PREFS_NAME = "nowbar_prefs"

    val cities = listOf(
        CityOption("cairo", "Cairo", 30.0444, 31.2357),
        CityOption("alex", "Alexandria", 31.2001, 29.9187),
        CityOption("giza", "Giza", 30.0131, 31.2089),
        CityOption("mansoura", "Mansoura", 31.0409, 31.3785),
        CityOption("riyadh", "Riyadh", 24.7136, 46.6753),
        CityOption("dubai", "Dubai", 25.2048, 55.2708)
    )

    private val _state = MutableStateFlow(PrefsSnapshot())
    val state: StateFlow<PrefsSnapshot> = _state.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _state.value = PrefsSnapshot(
            enabled = sp.getBoolean("enabled", true),
            showOnLockScreen = sp.getBoolean("showOnLockScreen", true),
            showWhileUnlocked = sp.getBoolean("showWhileUnlocked", true),
            showDailyBrief = sp.getBoolean("showDailyBrief", true),
            showMessages = sp.getBoolean("showMessages", true),
            demoMode = sp.getBoolean("demoMode", false),
            allOngoingNotifications = sp.getBoolean("allOngoingNotifications", false),
            lockScreenBottomOffsetDp = sp.getInt("lockScreenBottomOffsetDp", 165),
            unlockedTopOffsetDp = sp.getInt("unlockedTopOffsetDp", 44),
            cityKey = sp.getString("cityKey", "cairo") ?: "cairo"
        )
    }

    fun update(context: Context, transform: (PrefsSnapshot) -> PrefsSnapshot) {
        val updated = transform(_state.value)
        _state.value = updated
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putBoolean("enabled", updated.enabled)
            .putBoolean("showOnLockScreen", updated.showOnLockScreen)
            .putBoolean("showWhileUnlocked", updated.showWhileUnlocked)
            .putBoolean("showDailyBrief", updated.showDailyBrief)
            .putBoolean("showMessages", updated.showMessages)
            .putBoolean("demoMode", updated.demoMode)
            .putBoolean("allOngoingNotifications", updated.allOngoingNotifications)
            .putInt("lockScreenBottomOffsetDp", updated.lockScreenBottomOffsetDp)
            .putInt("unlockedTopOffsetDp", updated.unlockedTopOffsetDp)
            .putString("cityKey", updated.cityKey)
            .apply()
    }

    fun getSelectedCity(): CityOption {
        val key = _state.value.cityKey
        return cities.firstOrNull { it.key == key } ?: cities.first()
    }
}
