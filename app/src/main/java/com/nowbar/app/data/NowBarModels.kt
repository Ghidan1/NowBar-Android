package com.nowbar.app.data

import android.app.PendingIntent
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ActivityCategory(val emoji: String, val accentColor: Int) {
    MESSAGE("💬", 0xFF22C55E.toInt()),
    TIMER("⏱", 0xFFF59E0B.toInt()),
    NAVIGATION("🧭", 0xFF10B981.toInt()),
    SPORTS("⚽", 0xFFEF4444.toInt()),
    DELIVERY("🚗", 0xFF38BDF8.toInt()),
    RECORDER("🎙", 0xFFF43F5E.toInt()),
    GENERAL("🔔", 0xFF818CF8.toInt())
}

data class MediaInfo(
    val title: String,
    val artist: String,
    val packageName: String,
    val albumArt: Bitmap? = null,
    val isPlaying: Boolean = false
)

data class LiveActivityItem(
    val id: String,
    val category: ActivityCategory,
    val title: String,
    val subtitle: String,
    val badgeText: String = "",
    val packageName: String,
    val contentIntent: PendingIntent? = null,
    val primaryActionLabel: String? = null,
    val primaryActionIntent: PendingIntent? = null,
    val usesChronometer: Boolean = false,
    val chronometerBaseMs: Long = 0L,
    val isCountDown: Boolean = false
)

data class DailyBriefInfo(
    val greeting: String = "Good Evening",
    val temperatureText: String = "--°C",
    val weatherDesc: String = "Loading...",
    val cityName: String = "Cairo",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val nextEventText: String = "No upcoming events today"
)

data class NowBarState(
    val media: MediaInfo? = null,
    val activities: List<LiveActivityItem> = emptyList(),
    val dailyBrief: DailyBriefInfo = DailyBriefInfo()
)

object LiveActivityRepository {
    private val _realState = MutableStateFlow(NowBarState())
    private val _effectiveState = MutableStateFlow(NowBarState())
    val state: StateFlow<NowBarState> = _effectiveState.asStateFlow()

    var onMediaPlayPause: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onMediaPrevious: (() -> Unit)? = null

    private var demoPlaying = true

    fun updateMedia(media: MediaInfo?) {
        _realState.value = _realState.value.copy(media = media)
        recompute()
    }

    fun updateActivities(items: List<LiveActivityItem>) {
        _realState.value = _realState.value.copy(activities = items)
        recompute()
    }

    fun updateDailyBrief(brief: DailyBriefInfo) {
        _realState.value = _realState.value.copy(dailyBrief = brief)
        recompute()
    }

    fun recompute() {
        val prefs = NowBarPrefs.state.value
        val real = _realState.value
        if (prefs.demoMode) {
            val demoMedia = real.media ?: MediaInfo(
                title = "Kifak Inta",
                artist = "Fairuz",
                packageName = "demo.music",
                isPlaying = demoPlaying
            )
            val demoActivities = if (real.activities.isNotEmpty()) real.activities else listOf(
                LiveActivityItem(
                    id = "demo_maps",
                    category = ActivityCategory.NAVIGATION,
                    title = "14 min to Maadi",
                    subtitle = "Corniche El Nil • 6.2 km",
                    badgeText = "ETA 7:59 PM",
                    packageName = "com.google.android.apps.maps"
                ),
                LiveActivityItem(
                    id = "demo_sports",
                    category = ActivityCategory.SPORTS,
                    title = "Al Ahly 2 - 0 Zamalek",
                    subtitle = "Egyptian Premier League • Live",
                    badgeText = "68'",
                    packageName = "demo.sports"
                ),
                LiveActivityItem(
                    id = "demo_timer",
                    category = ActivityCategory.TIMER,
                    title = "Focus Timer",
                    subtitle = "Countdown running",
                    badgeText = "05:24",
                    packageName = "demo.clock"
                )
            )
            _effectiveState.value = NowBarState(
                media = demoMedia,
                activities = demoActivities,
                dailyBrief = real.dailyBrief
            )
        } else {
            _effectiveState.value = real
        }
    }

    fun togglePlayPause() {
        if (NowBarPrefs.state.value.demoMode && _realState.value.media == null) {
            demoPlaying = !demoPlaying
            recompute()
        } else {
            onMediaPlayPause?.invoke()
        }
    }

    fun skipNext() {
        onMediaNext?.invoke()
    }

    fun skipPrevious() {
        onMediaPrevious?.invoke()
    }
}
