package com.example.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.CashStatus
import com.example.data.model.ShiftBoard
import com.example.data.model.ShiftBooking
import com.example.data.model.ShiftOffer
import com.example.data.model.ShiftRules
import com.example.data.model.WorkStatus
import com.example.ui.components.CashSettlementPanel
import com.example.ui.components.DepositDueScreen
import com.example.ui.components.codLimitRule
import com.example.ui.screens.slots.ShiftDashboardCard
import com.example.ui.screens.slots.SlotsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.util.parseIsoMillis
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the delivery slot, deposit and COD screens drawn with the real composables and sample data.
 * Written to app/build/previews/ so they can be looked at before an app is built.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class SlotsPreviewScreenshotTest {
    @get:Rule val composeTestRule = createComposeRule()

    // Friday 18 Dec 2026, 9:30 AM India time
    private val now = parseIsoMillis("2026-12-18T09:30:00+05:30")!!

    private fun offer(id: String, date: String, name: String, from: String, to: String, wait: Double, pen: Double, max: Int, booked: Int, mine: String? = null) =
        ShiftOffer(id, date, name, from, to, "${date}T$from:00+05:30", "${date}T$to:00+05:30", wait, pen, max, booked, mine)

    private val running = ShiftBooking(
        id = "b0", slotId = "s1", date = "2026-12-18", name = "Morning", startsAt = "2026-12-18T08:00:00+05:30", endsAt = "2026-12-18T12:00:00+05:30",
        waitingAmount = 300.0, penaltyAmount = 50.0, freeCancelUntil = "2026-12-18T04:00:00+05:30", totalMinutes = 240, neededMinutes = 216,
        maxMissed = 0, onlineMinutes = 84, missedOffers = 0, slotEarnings = 120.0
    )
    private val tomorrow = ShiftBooking(
        id = "b1", slotId = "s3", date = "2026-12-19", name = "Evening rush", startsAt = "2026-12-19T17:00:00+05:30", endsAt = "2026-12-19T20:00:00+05:30",
        waitingAmount = 250.0, penaltyAmount = 40.0, freeCancelUntil = "2026-12-19T13:00:00+05:30", totalMinutes = 180, neededMinutes = 162
    )
    private val soon = ShiftBooking(
        id = "b2", slotId = "s2", date = "2026-12-18", name = "Lunch", startsAt = "2026-12-18T12:00:00+05:30", endsAt = "2026-12-18T15:00:00+05:30",
        waitingAmount = 200.0, penaltyAmount = 40.0, freeCancelUntil = "2026-12-18T08:00:00+05:30", totalMinutes = 180, neededMinutes = 162
    )

    private val board = ShiftBoard(
        rules = ShiftRules(cancelHours = 4.0, minOnlinePct = 90, maxMissed = 0, daysAhead = 7),
        slots = listOf(
            offer("s2", "2026-12-18", "Lunch", "12:00", "15:00", 200.0, 40.0, 4, 2, mine = "b2"),
            offer("s4", "2026-12-18", "Lunch extra", "13:00", "16:00", 180.0, 30.0, 2, 1),
            offer("s3", "2026-12-18", "Evening rush", "17:00", "20:00", 250.0, 40.0, 5, 4),
            offer("s5", "2026-12-18", "Night", "20:00", "23:00", 220.0, 40.0, 2, 2),
            offer("s1", "2026-12-19", "Morning", "08:00", "12:00", 300.0, 50.0, 3, 0),
            offer("s3", "2026-12-19", "Evening rush", "17:00", "20:00", 250.0, 40.0, 5, 3, mine = "b1"),
            offer("s1", "2026-12-20", "Morning", "08:00", "12:00", 300.0, 50.0, 3, 0)
        ),
        bookings = listOf(soon, tomorrow),
        history = listOf(
            ShiftBooking(id = "h1", name = "Morning", date = "2026-12-17", startsAt = "2026-12-17T08:00:00+05:30", endsAt = "2026-12-17T12:00:00+05:30", status = "completed",
                waitingAmount = 300.0, neededMinutes = 216, onlineMinutes = 231, slotEarnings = 140.0, guaranteePaid = 160.0, resultNote = "Waiting amount: Rs 160 added on top of trip pay"),
            ShiftBooking(id = "h2", name = "Evening rush", date = "2026-12-16", startsAt = "2026-12-16T17:00:00+05:30", endsAt = "2026-12-16T20:00:00+05:30", status = "completed",
                waitingAmount = 250.0, neededMinutes = 162, onlineMinutes = 175, slotEarnings = 310.0, resultNote = "Trip pay was more than the waiting amount"),
            ShiftBooking(id = "h3", name = "Night", date = "2026-12-15", startsAt = "2026-12-15T20:00:00+05:30", endsAt = "2026-12-15T23:00:00+05:30", status = "late_cancelled",
                penaltyCharged = 40.0, resultNote = "Cancelled less than 4 hours before the start")
        )
    )

    @Composable private fun Frame(content: @Composable ColumnScope.() -> Unit) {
        MyApplicationTheme(darkTheme = false) {
            Surface(color = Color(0xFFF1F5F9)) {
                Column(Modifier.width(390.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }

    @Composable private fun Caption(text: String) =
        Text(text, fontWeight = FontWeight.Bold, color = Color(0xFF475569), style = MaterialTheme.typography.labelLarge)

    private fun snap(name: String) {
        composeTestRule.onRoot().captureRoboImage(filePath = "build/previews/$name.png")
    }

    private fun slots(tab: Int, depositDue: Boolean = false) {
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SlotsScreen(
                    board = board, error = null, busyId = null, depositDue = depositDue, depositAmount = 500.0, now = now,
                    onClose = {}, onRefresh = {}, onBook = {}, onCancel = {}, initialTab = tab
                )
            }
        }
    }

    @Test fun slots_book_tab() { slots(0); snap("slots_1_book") }

    @Test fun slots_my_tab() { slots(1); snap("slots_2_my_slots") }

    @Test fun slots_history_tab() { slots(2); snap("slots_3_history") }

    @Test fun slots_locked_until_deposit() { slots(0, depositDue = true); snap("slots_4_deposit_locked") }

    @Test fun dashboard_slot_cards() {
        composeTestRule.setContent {
            Frame {
                Caption("Slot running (Online 1h 24m, trip pay ₹120 < waiting ₹300)")
                ShiftDashboardCard(WorkStatus(activeShift = running), now, onOpen = {})
                Caption("Next booked slot")
                ShiftDashboardCard(WorkStatus(nextShift = tomorrow), now, onOpen = {})
                Caption("No slot booked")
                ShiftDashboardCard(WorkStatus(), now, onOpen = {})
            }
        }
        snap("slots_5_dashboard_cards")
    }

    @Test fun deposit_screen() {
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                DepositDueScreen(amount = 500.0, isLoading = false, onPay = {}, onRefresh = {}, onSignOut = {})
            }
        }
        snap("slots_6_deposit_due")
    }

    @Test fun cod_limit_from_earnings() {
        // ₹1,060 COD cash, ₹420 unpaid earnings: ₹420 is cut automatically, ₹640 is left over the ₹300 limit
        val st = CashStatus(cashInHand = 640.0, cashLimit = 300.0, blocked = true, codStartLimit = 300.0, wallet = 0.0, autoAdjust = true)
        composeTestRule.setContent {
            Frame {
                Caption("Held ₹1,060 COD, earned ₹420: ₹420 adjusted, ₹640 left, limit ₹300")
                Text(codLimitRule(st).orEmpty(), style = MaterialTheme.typography.bodySmall)
                CashSettlementPanel(status = st, isLoading = false, onSubmit = { _, _, _ -> }, onPayOnline = {})
            }
        }
        snap("slots_7_cod_limit")
    }
}
