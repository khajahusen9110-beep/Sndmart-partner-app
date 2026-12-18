package com.example.data.model

import com.example.util.parseIsoMillis
import org.json.JSONArray
import org.json.JSONObject

/*
 * Security deposit, COD limit, proof-photo rule and delivery slots.
 * Server side: partner_work_status, partner_shift_board, partner_book_shift, partner_cancel_shift
 * (SQL file 20261222000000_partner_slots_deposit_cod.sql in the City Admin repo).
 */

private fun JSONObject.str(key: String): String? =
    if (isNull(key)) null else optString(key, "").takeIf { it.isNotBlank() && it != "null" }

private fun JSONObject.dbl(key: String): Double? =
    if (isNull(key) || !has(key)) null else optDouble(key).takeIf { !it.isNaN() }

/** One booking of a delivery slot (partner_shift_json on the server). */
data class ShiftBooking(
    val id: String,
    val slotId: String? = null,
    val date: String = "",
    val name: String = "",
    val startsAt: String = "",
    val endsAt: String = "",
    /** booked, cancelled, late_cancelled, admin_cancelled, completed, no_show */
    val status: String = "booked",
    val waitingAmount: Double = 0.0,
    val penaltyAmount: Double = 0.0,
    val freeCancelUntil: String? = null,
    val totalMinutes: Int = 0,
    val neededMinutes: Int = 0,
    val maxMissed: Int = 0,
    val onlineMinutes: Int = 0,
    val missedOffers: Int = 0,
    val slotEarnings: Double = 0.0,
    val guaranteePaid: Double = 0.0,
    val penaltyCharged: Double = 0.0,
    val resultNote: String? = null
) {
    val startsAtMillis: Long? get() = parseIsoMillis(startsAt)
    val endsAtMillis: Long? get() = parseIsoMillis(endsAt)
    val freeCancelUntilMillis: Long? get() = parseIsoMillis(freeCancelUntil)

    fun isRunning(now: Long): Boolean {
        val s = startsAtMillis ?: return false
        val e = endsAtMillis ?: return false
        return status == "booked" && now in s until e
    }

    /** Cancel is possible only before the start. */
    fun canCancel(now: Long): Boolean = status == "booked" && (startsAtMillis?.let { now < it } ?: false)

    /** What a cancel costs right now: free before [freeCancelUntil], the slot's penalty after it. */
    fun penaltyIfCancelled(now: Long): Double {
        if (!canCancel(now)) return 0.0
        val free = freeCancelUntilMillis ?: return 0.0
        return if (now >= free) penaltyAmount else 0.0
    }

    /** Online long enough so far for the waiting amount (live during the slot). */
    val onlineGoalMet: Boolean get() = onlineMinutes >= neededMinutes
    val missedOk: Boolean get() = missedOffers <= maxMissed

    /** The extra Sndmart pays at the end if the rules are kept: waiting amount minus trip pay, never below 0. */
    val topUpIfKept: Double get() = (waitingAmount - slotEarnings).coerceAtLeast(0.0)

    companion object {
        fun from(o: JSONObject): ShiftBooking = ShiftBooking(
            id = o.optString("id"),
            slotId = o.str("slot_id"),
            date = o.optString("date"),
            name = o.optString("name"),
            startsAt = o.optString("starts_at"),
            endsAt = o.optString("ends_at"),
            status = o.optString("status", "booked"),
            waitingAmount = o.optDouble("waiting_amount", 0.0),
            penaltyAmount = o.optDouble("penalty_amount", 0.0),
            freeCancelUntil = o.str("free_cancel_until"),
            totalMinutes = o.optInt("total_minutes"),
            neededMinutes = o.optInt("needed_minutes"),
            maxMissed = o.optInt("max_missed"),
            onlineMinutes = o.optInt("online_minutes"),
            missedOffers = o.optInt("missed_offers"),
            slotEarnings = o.optDouble("slot_earnings", 0.0),
            guaranteePaid = o.optDouble("guarantee_paid", 0.0),
            penaltyCharged = o.optDouble("penalty_charged", 0.0),
            resultNote = o.str("result_note")
        )

        fun list(a: JSONArray?): List<ShiftBooking> =
            if (a == null) emptyList() else (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { from(it) } }
    }
}

/** A slot the partner can book on one date. */
data class ShiftOffer(
    val slotId: String,
    val date: String,
    val name: String,
    val startTime: String,
    val endTime: String,
    val startsAt: String,
    val endsAt: String,
    val waitingAmount: Double,
    val penaltyAmount: Double,
    val maxPartners: Int,
    val booked: Int,
    val myBookingId: String?
) {
    val seatsLeft: Int get() = (maxPartners - booked).coerceAtLeast(0)
    val isMine: Boolean get() = myBookingId != null
    val isFull: Boolean get() = seatsLeft == 0 && !isMine
    val startsAtMillis: Long? get() = parseIsoMillis(startsAt)
    val endsAtMillis: Long? get() = parseIsoMillis(endsAt)

    /** True when this slot's time crosses another slot the partner already booked. */
    fun overlaps(bookings: List<ShiftBooking>): Boolean {
        val s = startsAtMillis ?: return false
        val e = endsAtMillis ?: return false
        return bookings.any { b ->
            b.status == "booked" && b.id != myBookingId &&
                (b.startsAtMillis ?: Long.MAX_VALUE) < e && (b.endsAtMillis ?: Long.MIN_VALUE) > s
        }
    }

    companion object {
        fun from(o: JSONObject) = ShiftOffer(
            slotId = o.optString("slot_id"),
            date = o.optString("date"),
            name = o.optString("name"),
            startTime = o.optString("start_time"),
            endTime = o.optString("end_time"),
            startsAt = o.optString("starts_at"),
            endsAt = o.optString("ends_at"),
            waitingAmount = o.optDouble("waiting_amount", 0.0),
            penaltyAmount = o.optDouble("penalty_amount", 0.0),
            maxPartners = o.optInt("max_partners", 1),
            booked = o.optInt("booked"),
            myBookingId = o.str("my_booking_id")
        )
    }
}

data class ShiftRules(
    val cancelHours: Double = 4.0,
    val minOnlinePct: Int = 90,
    val maxMissed: Int = 0,
    val daysAhead: Int = 7
)

/** Everything the Slots screen shows (rpc partner_shift_board). */
data class ShiftBoard(
    val rules: ShiftRules = ShiftRules(),
    val slots: List<ShiftOffer> = emptyList(),
    val bookings: List<ShiftBooking> = emptyList(),
    val history: List<ShiftBooking> = emptyList()
) {
    /** Dates that have at least one slot, in order. */
    val dates: List<String> get() = slots.map { it.date }.distinct()

    fun slotsOn(date: String): List<ShiftOffer> = slots.filter { it.date == date }

    companion object {
        fun from(o: JSONObject): ShiftBoard {
            val r = o.optJSONObject("rules")
            val s = o.optJSONArray("slots")
            return ShiftBoard(
                rules = ShiftRules(
                    cancelHours = r?.optDouble("cancel_hours", 4.0) ?: 4.0,
                    minOnlinePct = r?.optInt("min_online_pct", 90) ?: 90,
                    maxMissed = r?.optInt("max_missed", 0) ?: 0,
                    daysAhead = r?.optInt("days_ahead", 7) ?: 7
                ),
                slots = if (s == null) emptyList() else (0 until s.length()).mapNotNull { i -> s.optJSONObject(i)?.let { ShiftOffer.from(it) } },
                bookings = ShiftBooking.list(o.optJSONArray("bookings")),
                history = ShiftBooking.list(o.optJSONArray("history"))
            )
        }
    }
}

/** Dashboard summary (rpc partner_work_status). */
data class WorkStatus(
    /** not_required, due, paid, refunded, waived */
    val depositStatus: String = "not_required",
    val depositAmount: Double = 0.0,
    val requireProofPhotos: Boolean = false,
    val cashInHand: Double = 0.0,
    val cashLimit: Double? = null,
    val codStartLimit: Double? = null,
    val wallet: Double = 0.0,
    val blocked: Boolean = false,
    val activeShift: ShiftBooking? = null,
    val nextShift: ShiftBooking? = null
) {
    /** The partner has to pay the security deposit before going online or booking slots. */
    val depositDue: Boolean get() = depositStatus == "due" && depositAmount > 0.0

    companion object {
        fun from(o: JSONObject) = WorkStatus(
            depositStatus = o.optString("deposit_status", "not_required").ifBlank { "not_required" },
            depositAmount = o.optDouble("deposit_amount", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            requireProofPhotos = o.optBoolean("require_proof_photos", false),
            cashInHand = o.optDouble("cash_in_hand", 0.0),
            cashLimit = o.dbl("cash_limit"),
            codStartLimit = o.dbl("cod_start_limit"),
            wallet = o.optDouble("wallet", 0.0),
            blocked = o.optBoolean("blocked", false),
            activeShift = o.optJSONObject("active_shift")?.let { ShiftBooking.from(it) },
            nextShift = o.optJSONObject("next_shift")?.let { ShiftBooking.from(it) }
        )
    }
}
