package com.nowbar.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.nowbar.app.data.DailyBriefProvider
import com.nowbar.app.data.LiveActivityRepository
import com.nowbar.app.data.NowBarPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var btnAccessibility: MaterialButton
    private lateinit var btnNotificationAccess: MaterialButton
    private lateinit var btnCalendar: MaterialButton
    private lateinit var btnBattery: MaterialButton

    private val calendarPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionBadges()
        scope.launch { DailyBriefProvider.refresh(this@MainActivity) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NowBarPrefs.init(this)
        setContentView(R.layout.activity_main)

        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnNotificationAccess = findViewById(R.id.btnNotificationAccess)
        btnCalendar = findViewById(R.id.btnCalendar)
        btnBattery = findViewById(R.id.btnBattery)

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btnNotificationAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnCalendar.setOnClickListener {
            calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
        }
        btnBattery.setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        findViewById<MaterialButton>(R.id.btnAppInfo).setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }

        setupToggles()
        setupSliders()
        setupCitySpinner()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBadges()
        scope.launch {
            DailyBriefProvider.refresh(this@MainActivity)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun setupToggles() {
        val prefs = NowBarPrefs.state.value

        val swEnabled = findViewById<SwitchMaterial>(R.id.swEnabled)
        val swLockScreen = findViewById<SwitchMaterial>(R.id.swLockScreen)
        val swUnlocked = findViewById<SwitchMaterial>(R.id.swUnlocked)
        val swDailyBrief = findViewById<SwitchMaterial>(R.id.swDailyBrief)
        val swMessages = findViewById<SwitchMaterial>(R.id.swMessages)
        val swAllOngoing = findViewById<SwitchMaterial>(R.id.swAllOngoing)
        val swDemoMode = findViewById<SwitchMaterial>(R.id.swDemoMode)

        swEnabled.isChecked = prefs.enabled
        swLockScreen.isChecked = prefs.showOnLockScreen
        swUnlocked.isChecked = prefs.showWhileUnlocked
        swDailyBrief.isChecked = prefs.showDailyBrief
        swMessages.isChecked = prefs.showMessages
        swAllOngoing.isChecked = prefs.allOngoingNotifications
        swDemoMode.isChecked = prefs.demoMode

        swEnabled.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(enabled = checked) }
        }
        swLockScreen.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(showOnLockScreen = checked) }
        }
        swUnlocked.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(showWhileUnlocked = checked) }
        }
        swDailyBrief.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(showDailyBrief = checked) }
        }
        swMessages.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(showMessages = checked) }
        }
        swAllOngoing.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(allOngoingNotifications = checked) }
        }
        swDemoMode.setOnCheckedChangeListener { _, checked ->
            NowBarPrefs.update(this) { it.copy(demoMode = checked) }
            LiveActivityRepository.recompute()
        }
    }

    private fun setupSliders() {
        val prefs = NowBarPrefs.state.value

        val tvLockLabel = findViewById<TextView>(R.id.tvLockOffsetLabel)
        val seekLock = findViewById<SeekBar>(R.id.seekLockOffset)
        val minLockDp = 40
        seekLock.progress = (prefs.lockScreenBottomOffsetDp - minLockDp).coerceIn(0, 260)
        tvLockLabel.text = "Lock Screen Height (above fingerprint): ${prefs.lockScreenBottomOffsetDp} dp"

        seekLock.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val dpVal = minLockDp + progress
                tvLockLabel.text = "Lock Screen Height (above fingerprint): $dpVal dp"
                NowBarPrefs.update(this@MainActivity) { it.copy(lockScreenBottomOffsetDp = dpVal) }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        val tvUnlockedLabel = findViewById<TextView>(R.id.tvUnlockedOffsetLabel)
        val seekUnlocked = findViewById<SeekBar>(R.id.seekUnlockedOffset)
        val minUnlockedDp = 12
        seekUnlocked.progress = (prefs.unlockedTopOffsetDp - minUnlockedDp).coerceIn(0, 120)
        tvUnlockedLabel.text = "Unlocked Top Offset: ${prefs.unlockedTopOffsetDp} dp"

        seekUnlocked.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val dpVal = minUnlockedDp + progress
                tvUnlockedLabel.text = "Unlocked Top Offset: $dpVal dp"
                NowBarPrefs.update(this@MainActivity) { it.copy(unlockedTopOffsetDp = dpVal) }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun setupCitySpinner() {
        val spinner = findViewById<Spinner>(R.id.spinnerCity)
        val names = NowBarPrefs.cities.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        spinner.adapter = adapter

        val currentIdx = NowBarPrefs.cities.indexOfFirst { it.key == NowBarPrefs.state.value.cityKey }
            .coerceAtLeast(0)
        spinner.setSelection(currentIdx, false)

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = NowBarPrefs.cities[position]
                if (selected.key != NowBarPrefs.state.value.cityKey) {
                    NowBarPrefs.update(this@MainActivity) { it.copy(cityKey = selected.key) }
                    scope.launch {
                        DailyBriefProvider.refresh(this@MainActivity, forceWeather = true)
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun updatePermissionBadges() {
        val accEnabled = isAccessibilityServiceEnabled()
        btnAccessibility.text = if (accEnabled) {
            "✓ Overlay Service (Accessibility) — Active"
        } else {
            "○ Enable Overlay Service (Accessibility)"
        }

        val notifEnabled = NotificationManagerCompat.getEnabledListenerPackages(this)
            .contains(packageName)
        btnNotificationAccess.text = if (notifEnabled) {
            "✓ Media & Live Notifications — Active"
        } else {
            "○ Enable Media & Live Notifications"
        }

        val calEnabled = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        btnCalendar.text = if (calEnabled) {
            "✓ Calendar Access (Daily Brief) — Active"
        } else {
            "○ Allow Calendar Access (Optional)"
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIgnored = pm.isIgnoringBatteryOptimizations(packageName)
        btnBattery.text = if (batteryIgnored) {
            "✓ Background Activity (ColorOS) — Active"
        } else {
            "○ Allow Background Activity (ColorOS)"
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }
}
