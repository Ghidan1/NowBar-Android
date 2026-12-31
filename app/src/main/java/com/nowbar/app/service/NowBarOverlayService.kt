package com.nowbar.app.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nowbar.app.R
import com.nowbar.app.data.DailyBriefProvider
import com.nowbar.app.data.LiveActivityItem
import com.nowbar.app.data.LiveActivityRepository
import com.nowbar.app.data.MediaInfo
import com.nowbar.app.data.NowBarPrefs
import com.nowbar.app.data.NowBarState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class NowBarOverlayService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var keyguardManager: KeyguardManager

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isOverlayAttached = false

    private var isExpanded = false
    private var currentCardIndex = 0
    private var currentState = NowBarState()

    private sealed class PillCard {
        data class Media(val info: MediaInfo) : PillCard()
        data class Activity(val item: LiveActivityItem) : PillCard()
        object DailyBrief : PillCard()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT,
                Intent.ACTION_SCREEN_OFF -> {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) {
                        isExpanded = false
                    }
                    scope.launch {
                        DailyBriefProvider.refresh(this@NowBarOverlayService)
                    }
                    updateOverlayVisibilityAndPosition()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        NowBarPrefs.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)

        scope.launch {
            DailyBriefProvider.refresh(this@NowBarOverlayService, forceWeather = true)
        }

        scope.launch {
            combine(
                LiveActivityRepository.state,
                NowBarPrefs.state
            ) { state, prefs -> state to prefs }
                .collectLatest { (state, _) ->
                    currentState = state
                    updateOverlayVisibilityAndPosition()
                }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not inspecting window content; overlay updates reactively via StateFlow & screen state
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        detachOverlay()
        scope.cancel()
    }

    private fun buildPillCards(): List<PillCard> {
        val prefs = NowBarPrefs.state.value
        val cards = mutableListOf<PillCard>()
        currentState.media?.let { cards.add(PillCard.Media(it)) }
        currentState.activities.forEach { cards.add(PillCard.Activity(it)) }
        if (prefs.showDailyBrief) {
            cards.add(PillCard.DailyBrief)
        }
        return cards
    }

    private fun updateOverlayVisibilityAndPosition() {
        val prefs = NowBarPrefs.state.value
        val locked = keyguardManager.isKeyguardLocked
        val cards = buildPillCards()

        val shouldShow = prefs.enabled &&
            cards.isNotEmpty() &&
            ((locked && prefs.showOnLockScreen) || (!locked && prefs.showWhileUnlocked))

        if (!shouldShow) {
            isExpanded = false
            detachOverlay()
            return
        }

        ensureOverlayAttached()
        updateWindowPosition(locked, prefs.lockScreenBottomOffsetDp, prefs.unlockedTopOffsetDp)
        renderOverlay(cards)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayAttached() {
        if (isOverlayAttached && rootView != null) return

        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_now_bar, null)
        rootView = view

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(NowBarPrefs.state.value.lockScreenBottomOffsetDp)
        }
        layoutParams = params

        // Collapse when tapping outside the expanded card
        view.setOnTouchListener { _, event ->
            if (isExpanded && event.action == MotionEvent.ACTION_OUTSIDE) {
                setExpanded(false)
                true
            } else {
                false
            }
        }

        // Swipe up/down (Samsung Now Bar style) or left/right to flip cards, tap to expand
        val pillContainer = view.findViewById<View>(R.id.pillContainer)
        var downX = 0f
        var downY = 0f
        pillContainer.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val cards = buildPillCards()
                    val threshold = dp(28)
                    val isVerticalSwipe = abs(dy) > threshold && abs(dy) >= abs(dx)
                    val isHorizontalSwipe = abs(dx) > threshold && abs(dx) > abs(dy)

                    if (isVerticalSwipe) {
                        if (cards.size > 1) {
                            val next = dy < 0
                            currentCardIndex = if (next) {
                                (currentCardIndex + 1) % cards.size
                            } else {
                                (currentCardIndex - 1 + cards.size) % cards.size
                            }
                            animatePillFlipVertical(pillContainer, next)
                            renderOverlay(cards)
                        }
                    } else if (isHorizontalSwipe) {
                        if (cards.size > 1) {
                            val next = dx < 0
                            currentCardIndex = if (next) {
                                (currentCardIndex + 1) % cards.size
                            } else {
                                (currentCardIndex - 1 + cards.size) % cards.size
                            }
                            animatePillSwitch(pillContainer, next)
                            renderOverlay(cards)
                        }
                    } else if (abs(dx) < dp(16) && abs(dy) < dp(16)) {
                        setExpanded(true)
                    }
                    true
                }
                else -> false
            }
        }

        view.findViewById<ImageButton>(R.id.pillBtnPlayPause).setOnClickListener {
            LiveActivityRepository.togglePlayPause()
        }
        view.findViewById<ImageButton>(R.id.pillBtnNext).setOnClickListener {
            LiveActivityRepository.skipNext()
        }
        view.findViewById<ImageButton>(R.id.btnCollapse).setOnClickListener {
            setExpanded(false)
        }
        view.findViewById<ImageButton>(R.id.expandedBtnPrev).setOnClickListener {
            LiveActivityRepository.skipPrevious()
        }
        view.findViewById<ImageButton>(R.id.expandedBtnPlayPause).setOnClickListener {
            LiveActivityRepository.togglePlayPause()
        }
        view.findViewById<ImageButton>(R.id.expandedBtnNext).setOnClickListener {
            LiveActivityRepository.skipNext()
        }

        try {
            windowManager.addView(view, params)
            isOverlayAttached = true
        } catch (_: Exception) {
            isOverlayAttached = false
        }
    }

    private fun detachOverlay() {
        val view = rootView
        if (isOverlayAttached && view != null) {
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
        }
        isOverlayAttached = false
        rootView = null
        layoutParams = null
    }

    private fun updateWindowPosition(locked: Boolean, lockOffsetDp: Int, unlockedOffsetDp: Int) {
        val params = layoutParams ?: return
        val view = rootView ?: return
        if (!isOverlayAttached) return

        val desiredGravity = if (locked) {
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        } else {
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        }
        val desiredY = if (locked) dp(lockOffsetDp) else dp(unlockedOffsetDp)

        if (params.gravity != desiredGravity || params.y != desiredY) {
            params.gravity = desiredGravity
            params.y = desiredY
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun setExpanded(expand: Boolean) {
        if (isExpanded == expand) return
        isExpanded = expand
        val view = rootView ?: return
        val pillWrapper = view.findViewById<View>(R.id.pillWrapper)
        val expandedContainer = view.findViewById<View>(R.id.expandedContainer)

        if (expand) {
            pillWrapper.visibility = View.GONE
            expandedContainer.visibility = View.VISIBLE
            expandedContainer.alpha = 0f
            expandedContainer.scaleX = 0.92f
            expandedContainer.scaleY = 0.92f
            expandedContainer.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200)
                .start()
        } else {
            expandedContainer.visibility = View.GONE
            pillWrapper.visibility = View.VISIBLE
            pillWrapper.alpha = 0f
            pillWrapper.animate()
                .alpha(1f)
                .setDuration(160)
                .start()
        }
    }

    private fun animatePillSwitch(target: View, toLeft: Boolean) {
        val shift = if (toLeft) -dp(18).toFloat() else dp(18).toFloat()
        target.translationX = shift
        target.alpha = 0.65f
        target.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(180)
            .start()
    }

    private fun animatePillFlipVertical(target: View, swipeUp: Boolean) {
        val shiftY = if (swipeUp) dp(18).toFloat() else -dp(18).toFloat()
        target.translationY = shiftY
        target.scaleX = 0.94f
        target.scaleY = 0.94f
        target.alpha = 0.55f
        target.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(200)
            .start()
    }

    private fun renderOverlay(cards: List<PillCard>) {
        val view = rootView ?: return
        if (cards.isEmpty()) return

        if (currentCardIndex >= cards.size) {
            currentCardIndex = 0
        }

        val pillWrapper = view.findViewById<View>(R.id.pillWrapper)
        val expandedContainer = view.findViewById<View>(R.id.expandedContainer)
        pillWrapper.visibility = if (isExpanded) View.GONE else View.VISIBLE
        expandedContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE

        // Render collapsed pill
        val stackBack = view.findViewById<View>(R.id.stackBackView)
        stackBack.visibility = if (cards.size > 1) View.VISIBLE else View.GONE

        val pillIcon = view.findViewById<ImageView>(R.id.pillIcon)
        val pillEmoji = view.findViewById<TextView>(R.id.pillEmoji)
        val pillTitle = view.findViewById<TextView>(R.id.pillTitle)
        val pillSubtitle = view.findViewById<TextView>(R.id.pillSubtitle)
        val pillBadge = view.findViewById<TextView>(R.id.pillBadge)
        val pillPlayPause = view.findViewById<ImageButton>(R.id.pillBtnPlayPause)
        val pillNext = view.findViewById<ImageButton>(R.id.pillBtnNext)
        val pillCountDot = view.findViewById<TextView>(R.id.pillCountDot)

        pillBadge.visibility = View.GONE
        pillPlayPause.visibility = View.GONE
        pillNext.visibility = View.GONE
        pillCountDot.visibility = if (cards.size > 1) View.VISIBLE else View.GONE
        pillCountDot.text = "${currentCardIndex + 1}/${cards.size}"

        when (val active = cards[currentCardIndex]) {
            is PillCard.Media -> {
                pillEmoji.visibility = View.GONE
                pillIcon.visibility = View.VISIBLE
                if (active.info.albumArt != null) {
                    pillIcon.setPadding(0, 0, 0, 0)
                    pillIcon.setImageBitmap(active.info.albumArt)
                } else {
                    val pad = dp(7)
                    pillIcon.setPadding(pad, pad, pad, pad)
                    pillIcon.setImageResource(R.drawable.ic_music)
                }
                pillTitle.text = active.info.title
                pillSubtitle.text = active.info.artist.ifBlank { "Now Playing" }
                pillPlayPause.visibility = View.VISIBLE
                pillNext.visibility = View.VISIBLE
                pillPlayPause.setImageResource(
                    if (active.info.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
            }

            is PillCard.Activity -> {
                pillIcon.visibility = View.GONE
                pillEmoji.visibility = View.VISIBLE
                pillEmoji.text = active.item.category.emoji
                pillTitle.text = active.item.title
                pillSubtitle.text = active.item.subtitle.ifBlank { "Live Activity" }
                if (active.item.badgeText.isNotBlank()) {
                    pillBadge.visibility = View.VISIBLE
                    pillBadge.text = active.item.badgeText
                }
            }

            is PillCard.DailyBrief -> {
                val brief = currentState.dailyBrief
                pillEmoji.visibility = View.GONE
                pillIcon.visibility = View.VISIBLE
                val pad = dp(7)
                pillIcon.setPadding(pad, pad, pad, pad)
                pillIcon.setImageResource(R.drawable.ic_sparkle)
                pillTitle.text = "${brief.greeting} • ${brief.temperatureText}"
                pillSubtitle.text = "${brief.cityName} • ${brief.weatherDesc} • ${brief.batteryPercent}%"
            }
        }

        // Render expanded hub card
        val brief = currentState.dailyBrief
        view.findViewById<TextView>(R.id.briefGreeting).text = brief.greeting
        view.findViewById<TextView>(R.id.briefWeatherChip).text =
            "${brief.cityName} • ${brief.temperatureText} ${brief.weatherDesc}"
        val bolt = if (brief.isCharging) "⚡" else "🔋"
        view.findViewById<TextView>(R.id.briefSubline).text =
            "$bolt ${brief.batteryPercent}%  •  ${brief.nextEventText}"

        val activitiesContainer = view.findViewById<LinearLayout>(R.id.activitiesContainer)
        activitiesContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (item in currentState.activities) {
            val row = inflater.inflate(R.layout.item_live_activity, activitiesContainer, false)
            row.findViewById<TextView>(R.id.itemEmoji).text = item.category.emoji
            row.findViewById<TextView>(R.id.itemTitle).text = item.title
            val sub = row.findViewById<TextView>(R.id.itemSubtitle)
            if (item.subtitle.isNotBlank()) {
                sub.visibility = View.VISIBLE
                sub.text = item.subtitle
            } else {
                sub.visibility = View.GONE
            }
            val badge = row.findViewById<TextView>(R.id.itemBadge)
            if (item.badgeText.isNotBlank()) {
                badge.visibility = View.VISIBLE
                badge.text = item.badgeText
            } else {
                badge.visibility = View.GONE
            }
            row.setOnClickListener {
                try {
                    item.contentIntent?.send()
                    setExpanded(false)
                } catch (_: Exception) {
                }
            }
            activitiesContainer.addView(row)
        }
        activitiesContainer.visibility =
            if (currentState.activities.isNotEmpty()) View.VISIBLE else View.GONE

        // Render expanded media section
        val mediaCard = view.findViewById<View>(R.id.expandedMediaCard)
        val media = currentState.media
        if (media != null) {
            mediaCard.visibility = View.VISIBLE
            val artView = view.findViewById<ImageView>(R.id.expandedMediaArt)
            if (media.albumArt != null) {
                artView.setPadding(0, 0, 0, 0)
                artView.setImageBitmap(media.albumArt)
            } else {
                val pad = dp(8)
                artView.setPadding(pad, pad, pad, pad)
                artView.setImageResource(R.drawable.ic_music)
            }
            view.findViewById<TextView>(R.id.expandedMediaTitle).text = media.title
            view.findViewById<TextView>(R.id.expandedMediaArtist).text =
                media.artist.ifBlank { "Now Playing" }
            view.findViewById<ImageButton>(R.id.expandedBtnPlayPause).setImageResource(
                if (media.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
        } else {
            mediaCard.visibility = View.GONE
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
