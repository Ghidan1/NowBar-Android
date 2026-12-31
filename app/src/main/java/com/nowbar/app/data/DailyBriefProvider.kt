package com.nowbar.app.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object DailyBriefProvider {
    private var lastWeatherFetchMs: Long = 0L
    private var lastWeatherCityKey: String = ""
    private var cachedTemp: String = "21°C"
    private var cachedDesc: String = "Clear"

    suspend fun refresh(context: Context, forceWeather: Boolean = false) {
        val city = NowBarPrefs.getSelectedCity()
        val now = System.currentTimeMillis()
        if (forceWeather || lastWeatherCityKey != city.key || now - lastWeatherFetchMs > 30 * 60 * 1000L) {
            fetchWeather(city)
        }

        val (batteryPct, isCharging) = readBattery(context)
        val nextEvent = readNextCalendarEvent(context)
        val greeting = buildGreeting()

        LiveActivityRepository.updateDailyBrief(
            DailyBriefInfo(
                greeting = greeting,
                temperatureText = cachedTemp,
                weatherDesc = cachedDesc,
                cityName = city.name,
                batteryPercent = batteryPct,
                isCharging = isCharging,
                nextEventText = nextEvent
            )
        )
    }

    private fun buildGreeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour in 5..11 -> "Good Morning"
            hour in 12..16 -> "Good Afternoon"
            else -> "Good Evening"
        }
    }

    private fun readBattery(context: Context): Pair<Int, Boolean> {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val intent = context.registerReceiver(null, filter) ?: return 100 to false
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    private fun readNextCalendarEvent(context: Context): String {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return "Tap Calendar permission for events"

        return try {
            val now = System.currentTimeMillis()
            val endOfDay = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
            }.timeInMillis

            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, now)
            ContentUris.appendId(builder, endOfDay)

            val projection = arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN
            )
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val title = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: "Event"
                    val begin = cursor.getLong(1)
                    val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(begin))
                    "Next: $title at $timeStr"
                } else {
                    "No more events today"
                }
            } ?: "No more events today"
        } catch (_: Exception) {
            "No upcoming events"
        }
    }

    private suspend fun fetchWeather(city: CityOption) = withContext(Dispatchers.IO) {
        try {
            val urlStr =
                "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}&current=temperature_2m,weather_code"
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
            }
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val current = JSONObject(body).getJSONObject("current")
                val temp = Math.round(current.getDouble("temperature_2m")).toInt()
                val code = current.getInt("weather_code")
                cachedTemp = "${temp}°C"
                cachedDesc = mapWeatherCode(code)
                lastWeatherFetchMs = System.currentTimeMillis()
                lastWeatherCityKey = city.key
            }
            conn.disconnect()
        } catch (_: Exception) {
            // Keep last cached value gracefully when offline
        }
    }

    private fun mapWeatherCode(code: Int): String = when (code) {
        0 -> "Clear"
        1, 2 -> "Partly Cloudy"
        3 -> "Cloudy"
        45, 48 -> "Foggy"
        51, 53, 55, 61, 63, 65 -> "Rain"
        80, 81, 82 -> "Showers"
        95, 96, 99 -> "Storm"
        else -> "Mild"
    }
}
