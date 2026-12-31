package com.nowbar.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.nowbar.app.data.ActivityCategory
import com.nowbar.app.data.LiveActivityItem
import com.nowbar.app.data.LiveActivityRepository
import com.nowbar.app.data.MediaInfo
import com.nowbar.app.data.NowBarPrefs

class NowBarNotificationListener : NotificationListenerService() {

    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindBestMediaController(controllers)
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            publishMedia(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishMedia(activeController)
        }

        override fun onSessionDestroyed() {
            refreshMediaSessions()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NowBarPrefs.init(this)
        setupMediaTracking()
        refreshOngoingNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        cleanupMediaTracking()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        refreshOngoingNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refreshOngoingNotifications()
    }

    private fun setupMediaTracking() {
        try {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaSessionManager = mgr
            val component = ComponentName(this, NowBarNotificationListener::class.java)
            mgr.addOnActiveSessionsChangedListener(sessionListener, component)
            refreshMediaSessions()
        } catch (_: SecurityException) {
            // Notification access not yet granted
        }
    }

    private fun cleanupMediaTracking() {
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionListener)
            activeController?.unregisterCallback(mediaCallback)
            activeController = null
        } catch (_: Exception) {
        }
    }

    private fun refreshMediaSessions() {
        try {
            val component = ComponentName(this, NowBarNotificationListener::class.java)
            val controllers = mediaSessionManager?.getActiveSessions(component)
            bindBestMediaController(controllers)
        } catch (_: Exception) {
        }
    }

    private fun bindBestMediaController(controllers: List<MediaController>?) {
        activeController?.unregisterCallback(mediaCallback)
        activeController = null

        val chosen = controllers?.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers?.firstOrNull {
            val st = it.playbackState?.state
            st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING
        }

        if (chosen == null) {
            LiveActivityRepository.onMediaPlayPause = null
            LiveActivityRepository.onMediaNext = null
            LiveActivityRepository.onMediaPrevious = null
            LiveActivityRepository.updateMedia(null)
            return
        }

        activeController = chosen
        chosen.registerCallback(mediaCallback)

        LiveActivityRepository.onMediaPlayPause = {
            val playing = chosen.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) chosen.transportControls.pause() else chosen.transportControls.play()
        }
        LiveActivityRepository.onMediaNext = {
            chosen.transportControls.skipToNext()
        }
        LiveActivityRepository.onMediaPrevious = {
            chosen.transportControls.skipToPrevious()
        }
        publishMedia(chosen)
    }

    private fun publishMedia(controller: MediaController?) {
        if (controller == null) {
            LiveActivityRepository.updateMedia(null)
            return
        }
        val meta = controller.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: "Playing Media"
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING

        LiveActivityRepository.updateMedia(
            MediaInfo(
                title = title,
                artist = artist,
                packageName = controller.packageName,
                albumArt = art,
                isPlaying = isPlaying
            )
        )
    }

    private fun refreshOngoingNotifications() {
        val sbns = try {
            activeNotifications ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }

        val prefs = NowBarPrefs.state.value
        val showAllOngoing = prefs.allOngoingNotifications
        val showMessages = prefs.showMessages
        val items = mutableListOf<LiveActivityItem>()
        val timeFmt = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())

        // Sort newest first so latest WhatsApp / live updates appear at the top
        val sortedSbns = sbns.sortedByDescending { it.postTime }

        for (sbn in sortedSbns) {
            if (sbn.packageName == packageName) continue
            val n = sbn.notification ?: continue
            val extras = n.extras ?: continue

            // Skip media-style notifications (handled via MediaSessionManager)
            if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) continue
            // Skip group summary headers (e.g. "3 new messages from 2 chats")
            if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue

            val isOngoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 || sbn.isOngoing
            val usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
            val category = classifyNotification(sbn.packageName, n, usesChronometer)

            val isMessage = category == ActivityCategory.MESSAGE
            if (isMessage && !showMessages) continue
            if (!isMessage) {
                if (!showAllOngoing && !isOngoing && category == ActivityCategory.GENERAL) continue
                if (!isOngoing && !usesChronometer && category != ActivityCategory.SPORTS) continue
            }

            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            if (title.isBlank() && text.isBlank()) continue

            val firstAction = n.actions?.firstOrNull()
            val isCountDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
            val badge = when {
                isMessage && sbn.postTime > 0L -> timeFmt.format(java.util.Date(sbn.postTime))
                subText.isNotBlank() -> subText.take(16)
                else -> ""
            }

            items.add(
                LiveActivityItem(
                    id = sbn.key,
                    category = category,
                    title = title.ifBlank { text },
                    subtitle = if (title.isNotBlank()) text.ifBlank { subText } else subText,
                    badgeText = badge,
                    packageName = sbn.packageName,
                    contentIntent = n.contentIntent,
                    primaryActionLabel = firstAction?.title?.toString(),
                    primaryActionIntent = firstAction?.actionIntent,
                    usesChronometer = usesChronometer,
                    chronometerBaseMs = n.`when`,
                    isCountDown = isCountDown
                )
            )
        }

        LiveActivityRepository.updateActivities(items.take(8))
    }

    private fun classifyNotification(
        pkg: String,
        n: Notification,
        usesChronometer: Boolean
    ): ActivityCategory {
        val p = pkg.lowercase()
        return when {
            p.contains("whatsapp") || p.contains("telegram") || p.contains("facebook.orca") ||
                p.contains("messaging") || p.contains(".mms") || p.contains("instagram") ||
                p.contains("signal") || p.contains("viber") ||
                n.category == Notification.CATEGORY_MESSAGE ->
                ActivityCategory.MESSAGE
            p.contains("maps") || p.contains("waze") || n.category == Notification.CATEGORY_NAVIGATION ->
                ActivityCategory.NAVIGATION
            p.contains("clock") || p.contains("deskclock") || p.contains("alarm") || p.contains("timer") ->
                ActivityCategory.TIMER
            p.contains("recorder") || p.contains("soundrecorder") ->
                ActivityCategory.RECORDER
            p.contains("uber") || p.contains("careem") || p.contains("indrive") ||
                p.contains("talabat") || p.contains("breadfast") || p.contains("instashop") ->
                ActivityCategory.DELIVERY
            p.contains("fotmob") || p.contains("sofascore") || p.contains("365scores") ||
                p.contains("googlequicksearchbox") ->
                ActivityCategory.SPORTS
            usesChronometer -> ActivityCategory.TIMER
            else -> ActivityCategory.GENERAL
        }
    }
}
