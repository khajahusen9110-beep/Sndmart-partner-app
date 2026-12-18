package com.example.util

import com.example.data.model.CashStatus
import com.example.data.model.DeliveryEarning
import com.example.data.model.ShiftBoard
import com.example.data.model.ShiftBooking
import com.example.data.model.ShiftOffer
import com.example.data.model.WorkStatus
import com.example.ui.components.codLimitRule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.TimeZone

/** Slot booking rules, deposit and COD limit text, parsed the way the server sends them. Robolectric: org.json is Android's. */
@RunWith(RobolectricTestRunner::class)
class WorkModelsTest {
    private fun ms(iso: String) = parseIsoMillis(iso)!!

    private val booking = ShiftBooking(
        id = "b1", name = "Morning", date = "2026-12-19",
        startsAt = "2026-12-19T08:00:00+05:30", endsAt = "2026-12-19T12:00:00+05:30",
        freeCancelUntil = "2026-12-19T04:00:00+05:30",
        waitingAmount = 300.0, penaltyAmount = 50.0, neededMinutes = 216, maxMissed = 0
    )

    @Test fun cancel_is_free_until_four_hours_before_then_costs_the_penalty() {
        assertTrue(booking.canCancel(ms("2026-12-19T03:59:00+05:30")))
        assertEquals(0.0, booking.penaltyIfCancelled(ms("2026-12-19T03:59:00+05:30")), 0.001)
        assertEquals(50.0, booking.penaltyIfCancelled(ms("2026-12-19T04:00:00+05:30")), 0.001)
        assertEquals(50.0, booking.penaltyIfCancelled(ms("2026-12-19T07:59:00+05:30")), 0.001)
        // after the start: no cancel at all, the slot must be completed
        assertFalse(booking.canCancel(ms("2026-12-19T08:00:00+05:30")))
        assertEquals(0.0, booking.penaltyIfCancelled(ms("2026-12-19T09:00:00+05:30")), 0.001)
        assertFalse(booking.copy(status = "cancelled").canCancel(ms("2026-12-19T01:00:00+05:30")))
    }

    @Test fun running_only_between_start_and_end_while_booked() {
        assertFalse(booking.isRunning(ms("2026-12-19T07:59:00+05:30")))
        assertTrue(booking.isRunning(ms("2026-12-19T08:00:00+05:30")))
        assertTrue(booking.isRunning(ms("2026-12-19T11:59:00+05:30")))
        assertFalse(booking.isRunning(ms("2026-12-19T12:00:00+05:30")))
        assertFalse(booking.copy(status = "completed").isRunning(ms("2026-12-19T09:00:00+05:30")))
    }

    @Test fun waiting_top_up_is_the_bigger_amount_rule() {
        // trip pay 120 < waiting 300: Sndmart adds 180; trip pay 350: nothing to add
        assertEquals(180.0, booking.copy(slotEarnings = 120.0).topUpIfKept, 0.001)
        assertEquals(0.0, booking.copy(slotEarnings = 350.0).topUpIfKept, 0.001)
        assertTrue(booking.copy(onlineMinutes = 216).onlineGoalMet)
        assertFalse(booking.copy(onlineMinutes = 215).onlineGoalMet)
        assertFalse(booking.copy(missedOffers = 1).missedOk)
    }

    @Test fun offers_count_seats_and_clashes() {
        val o = ShiftOffer("s2", "2026-12-19", "Late morning", "10:00", "14:00", "2026-12-19T10:00:00+05:30", "2026-12-19T14:00:00+05:30", 250.0, 40.0, 3, 3, null)
        assertEquals(0, o.seatsLeft)
        assertTrue(o.isFull)
        assertFalse(o.copy(myBookingId = "b9").isFull)
        assertTrue(o.overlaps(listOf(booking)))
        assertFalse(o.overlaps(listOf(booking.copy(status = "cancelled"))))
        val after = o.copy(startsAt = "2026-12-19T12:00:00+05:30", endsAt = "2026-12-19T15:00:00+05:30")
        assertFalse("touching end to start is not a clash", after.overlaps(listOf(booking)))
    }

    @Test fun board_parses_the_server_json() {
        val json = JSONObject(
            """
            {"rules":{"cancel_hours":4,"min_online_pct":90,"max_missed":0,"days_ahead":7},
             "slots":[
               {"slot_id":"s1","date":"2026-12-19","name":"Morning","start_time":"08:00:00","end_time":"12:00:00",
                "starts_at":"2026-12-19T08:00:00+05:30","ends_at":"2026-12-19T12:00:00+05:30",
                "waiting_amount":300,"penalty_amount":50,"max_partners":3,"booked":1,"my_booking_id":"b1"},
               {"slot_id":"s2","date":"2026-12-20","name":"Evening","start_time":"17:00","end_time":"20:00",
                "starts_at":"2026-12-20T17:00:00+05:30","ends_at":"2026-12-20T20:00:00+05:30",
                "waiting_amount":200,"penalty_amount":30,"max_partners":2,"booked":0,"my_booking_id":null}],
             "bookings":[{"id":"b1","slot_id":"s1","date":"2026-12-19","name":"Morning","starts_at":"2026-12-19T08:00:00+05:30",
                "ends_at":"2026-12-19T12:00:00+05:30","status":"booked","waiting_amount":300,"penalty_amount":50,
                "free_cancel_until":"2026-12-19T04:00:00+05:30","needed_minutes":216,"max_missed":0}],
             "history":[{"id":"h1","name":"Morning","date":"2026-12-17","status":"completed","guarantee_paid":120.5,"result_note":null}]}
            """
        )
        val b = ShiftBoard.from(json)
        assertEquals(4.0, b.rules.cancelHours, 0.001)
        assertEquals(listOf("2026-12-19", "2026-12-20"), b.dates)
        assertEquals("b1", b.slotsOn("2026-12-19").single().myBookingId)
        assertNull(b.slotsOn("2026-12-20").single().myBookingId)
        assertEquals(216, b.bookings.single().neededMinutes)
        assertEquals(120.5, b.history.single().guaranteePaid, 0.001)
        assertNull(b.history.single().resultNote)
    }

    @Test fun deposit_due_only_with_an_amount() {
        val w = WorkStatus.from(JSONObject("""{"deposit_status":"due","deposit_amount":500,"require_proof_photos":false,"cash_limit":null,"active_shift":null}"""))
        assertTrue(w.depositDue)
        assertNull(w.cashLimit)
        assertFalse(w.requireProofPhotos)
        assertNull(w.activeShift)
        assertFalse(WorkStatus(depositStatus = "due", depositAmount = 0.0).depositDue)
        assertFalse(WorkStatus(depositStatus = "paid", depositAmount = 500.0).depositDue)
        assertEquals("not_required", WorkStatus.from(JSONObject("{}")).depositStatus)
    }

    @Test fun slot_text_formats() {
        assertEquals("8:00 AM", SlotFormat.time12("08:00"))
        assertEquals("12:30 PM", SlotFormat.time12("12:30:00"))
        assertEquals("12:15 AM", SlotFormat.time12("00:15"))
        assertEquals("8:00 PM", SlotFormat.time12("20:00"))
        assertEquals("3h 36m", SlotFormat.minutes(216))
        assertEquals("45m", SlotFormat.minutes(45))
        assertEquals("8:00 AM", SlotFormat.clock(ms("2026-12-19T02:30:00Z")))
        val now = ms("2026-12-18T23:30:00+05:30")
        assertEquals("Today", SlotFormat.dayLabel("2026-12-18", now))
        assertEquals("Tomorrow", SlotFormat.dayLabel("2026-12-19", now))
        assertEquals("Yesterday", SlotFormat.dayLabel("2026-12-17", now))
        assertEquals("Sun, 20 Dec", SlotFormat.dayLabel("2026-12-20", now))
        assertEquals("Tomorrow, 8:00 AM", SlotFormat.dayClock(ms("2026-12-19T08:00:00+05:30"), now))
        assertEquals("8h 30m", SlotFormat.until(ms("2026-12-19T08:00:00+05:30"), now))
        assertEquals("now", SlotFormat.until(now - 1, now))
        assertEquals("1d 7h", SlotFormat.until(now + (31 * 60 + 30) * 60_000L, now))
        assertEquals("70", SlotFormat.rupees(70.0))
        assertEquals("70.50", SlotFormat.rupees(70.5))
    }

    @Test fun today_counts_only_real_deliveries() {
        val utc = TimeZone.getTimeZone("UTC")
        val now = ms("2026-12-18T12:00:00Z")
        fun e(id: String, net: Double, source: String) = DeliveryEarning(id = id, netEarning = net, status = "pending", createdAt = "2026-12-18T09:00:00Z", source = source)
        val s = todayEarnings(
            listOf(
                e("1", 70.0, "delivery"), e("2", 40.0, "delivery"),
                e("3", -500.0, "cash_adjust"), e("4", 180.0, "slot_guarantee"), e("5", -50.0, "slot_penalty"), e("6", 100.0, "weekly_incentive")
            ),
            now, utc
        )
        assertEquals(2, s.deliveries)
        // cash adjust is the partner's own COD cash, so it is left out of today's total
        assertEquals(70.0 + 40.0 + 180.0 - 50.0 + 100.0, s.total, 0.001)
    }

    @Test fun cod_limit_rule_only_with_the_new_server() {
        assertNull(codLimitRule(CashStatus(cashInHand = 100.0, cashLimit = 2000.0)))
        val text = codLimitRule(CashStatus(cashInHand = 100.0, cashLimit = 420.0, codStartLimit = 300.0, wallet = 420.0, autoAdjust = true))!!
        assertTrue(text, text.startsWith("Your COD limit is ₹300 or your unpaid earnings"))
    }
}
