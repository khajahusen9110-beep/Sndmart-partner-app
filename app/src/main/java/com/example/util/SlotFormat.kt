package com.example.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Text for delivery slots. Slot times are India time, whatever the phone's time zone is. */
object SlotFormat {
    val IST: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    fun rupees(amount: Double): String =
        if (amount % 1.0 == 0.0) amount.toLong().toString() else String.format(Locale.US, "%.2f", amount)

    /** "08:00" or "08:00:00" → "8:00 AM" */
    fun time12(hhmm: String): String {
        val parts = hhmm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return hhmm
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val h12 = if (h % 12 == 0) 12 else h % 12
        return String.format(Locale.US, "%d:%02d %s", h12, m, if (h < 12) "AM" else "PM")
    }

    /** Clock time of an instant in India: "8:00 AM". */
    fun clock(millis: Long): String =
        SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = IST }.format(millis).uppercase(Locale.US)

    private fun dayIndex(millis: Long): Long {
        val c = Calendar.getInstance(IST).apply { timeInMillis = millis }
        return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
    }

    private fun dateMillis(iso: String): Long? = try {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = IST; isLenient = false }.parse(iso)?.time
    } catch (e: Exception) {
        null
    }

    /** "2026-12-18" → "Today" / "Tomorrow" / "Sun, 20 Dec" (relative to [now]). */
    fun dayLabel(isoDate: String, now: Long = System.currentTimeMillis()): String {
        val d = dateMillis(isoDate) ?: return isoDate
        val diff = dayIndex(d) - dayIndex(now)
        val sameYear = Calendar.getInstance(IST).apply { timeInMillis = d }.get(Calendar.YEAR) ==
            Calendar.getInstance(IST).apply { timeInMillis = now }.get(Calendar.YEAR)
        return when {
            diff == 0L -> "Today"
            diff == 1L -> "Tomorrow"
            diff == -1L -> "Yesterday"
            else -> SimpleDateFormat(if (sameYear) "EEE, d MMM" else "d MMM yyyy", Locale.US).apply { timeZone = IST }.format(d)
        }
    }

    /** "Today, 4:00 AM" for an instant. */
    fun dayClock(millis: Long, now: Long = System.currentTimeMillis()): String {
        val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = IST }.format(millis)
        return "${dayLabel(iso, now)}, ${clock(millis)}"
    }

    /** 216 → "3h 36m", 45 → "45m". */
    fun minutes(total: Int): String {
        val m = total.coerceAtLeast(0)
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }

    /** Time until [target]: "2d 7h", "2h 15m", "8m", "now". */
    fun until(target: Long, now: Long = System.currentTimeMillis()): String {
        val mins = ((target - now) / 60_000L).toInt()
        return when {
            mins <= 0 -> "now"
            mins >= 24 * 60 -> "${mins / (24 * 60)}d ${(mins % (24 * 60)) / 60}h"
            else -> minutes(mins)
        }
    }
}
