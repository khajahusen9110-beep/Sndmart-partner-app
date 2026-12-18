package com.example.ui.screens.slots

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.ShiftBoard
import com.example.data.model.ShiftBooking
import com.example.data.model.ShiftOffer
import com.example.data.model.ShiftRules
import com.example.data.model.WorkStatus
import com.example.ui.MainViewModel
import com.example.ui.theme.EmeraldPrimary
import com.example.util.SlotFormat
import kotlinx.coroutines.delay

private val Indigo = Color(0xFF4338CA)
private val IndigoSoft = Color(0xFFEEF2FF)
private val IndigoLine = Color(0xFFC7D2FE)
private val Ink = Color(0xFF0F172A)
private val Muted = Color(0xFF64748B)
private val Line = Color(0xFFE2E8F0)
private val Green = Color(0xFF047857)
private val GreenSoft = Color(0xFFD1FAE5)
private val Red = Color(0xFFB91C1C)
private val RedSoft = Color(0xFFFEE2E2)
private val AmberDark = Color(0xFF92400E)
private val AmberSoft = Color(0xFFFEF3C7)

private fun rs(v: Double) = "₹" + SlotFormat.rupees(v)

private fun missRule(maxMissed: Int) =
    if (maxMissed <= 0) "do not miss or reject any order" else "miss or reject at most $maxMissed ${if (maxMissed == 1) "order" else "orders"}"

/** Re-reads the clock every 30 s so countdowns and "can cancel" stay right. */
@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    return now
}

// ---------------------------------------------------------------------------------------------- dashboard card

/** Dashboard: the running slot with live progress, else the next booked slot, else a "Book slots" invitation. */
@Composable
fun ShiftDashboardCard(status: WorkStatus, now: Long, onOpen: () -> Unit) {
    val active = status.activeShift?.takeIf { (it.endsAtMillis ?: Long.MAX_VALUE) > now }
    val next = status.nextShift
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().testTag("shift_dashboard_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = if (active != null) Color.Transparent else IndigoSoft)
    ) {
        when {
            active != null -> RunningSlotPart(active, now)
            next != null -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.EventAvailable, null, tint = Indigo, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Next slot booked", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = Indigo, modifier = Modifier.weight(1f))
                    next.startsAtMillis?.let { Text("in " + SlotFormat.until(it, now), fontWeight = FontWeight.Bold, color = Indigo, fontSize = 13.sp) }
                }
                Text(
                    "${next.name} · ${next.startsAtMillis?.let { SlotFormat.dayClock(it, now) } ?: next.date} – ${next.endsAtMillis?.let { SlotFormat.clock(it) } ?: ""}",
                    fontWeight = FontWeight.Bold, color = Ink, fontSize = 14.sp
                )
                Text(
                    "Waiting amount ${rs(next.waitingAmount)} · Be online from the start." +
                        (next.freeCancelUntilMillis?.takeIf { now < it }?.let { " Free cancel till ${SlotFormat.dayClock(it, now)}." } ?: ""),
                    fontSize = 12.sp, color = Muted
                )
            }
            else -> Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.CalendarMonth, null, tint = Indigo)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Book delivery slots", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = Indigo)
                    Text("Booked partners get orders first, and a waiting amount even when orders are few.", fontSize = 12.sp, color = Muted)
                }
                Icon(Icons.Filled.ChevronRight, null, tint = Indigo)
            }
        }
    }
}

@Composable
private fun RunningSlotPart(b: ShiftBooking, now: Long) {
    Column(
        Modifier.fillMaxWidth()
            .background(Brush.linearGradient(listOf(Color(0xFF4338CA), Color(0xFF6D28D9))))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF86EFAC)))
            Spacer(Modifier.width(8.dp))
            Text("SLOT RUNNING · ${b.name}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            b.endsAtMillis?.let { Text("till ${SlotFormat.clock(it)}", color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
        ProgressLine(
            label = "Online ${SlotFormat.minutes(b.onlineMinutes)} of ${SlotFormat.minutes(b.neededMinutes)} needed",
            progress = if (b.neededMinutes > 0) b.onlineMinutes.toFloat() / b.neededMinutes else 1f,
            ok = b.onlineGoalMet
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniStat("Trip pay", rs(b.slotEarnings), Modifier.weight(1f))
            MiniStat("Waiting amount", rs(b.waitingAmount), Modifier.weight(1f))
            MiniStat("Missed orders", if (b.maxMissed > 0) "${b.missedOffers} / ${b.maxMissed}" else "${b.missedOffers}", Modifier.weight(1f), warn = !b.missedOk)
        }
        Text(
            when {
                !b.missedOk -> "You missed more orders than allowed, so the waiting amount is lost for this slot. Trip pay and incentives still count."
                b.topUpIfKept > 0 -> "Stay online and accept every order: you get at least ${rs(b.waitingAmount)} for this slot (Sndmart adds ${rs(b.topUpIfKept)} if orders stay few)."
                else -> "Your trip pay is already more than the waiting amount. Keep going!"
            },
            color = Color.White.copy(alpha = 0.92f), fontSize = 12.sp
        )
    }
}

@Composable
private fun ProgressLine(label: String, progress: Float, ok: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
            color = if (ok) Color(0xFF86EFAC) else Color.White,
            trackColor = Color.White.copy(alpha = 0.25f)
        )
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier = Modifier, warn: Boolean = false) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = if (warn) 0.28f else 0.16f)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, maxLines = 1)
        Text(value, color = if (warn) Color(0xFFFECACA) else Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
    }
}

/** Asked before going offline while a booked slot runs. */
@Composable
fun OfflineDuringSlotDialog(b: ShiftBooking, onStay: () -> Unit, onGoOffline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        icon = { Icon(Icons.Filled.Warning, null, tint = Color(0xFFD97706)) },
        title = { Text("Your slot is running") },
        text = {
            Text(
                "You booked ${b.name} till ${b.endsAtMillis?.let { SlotFormat.clock(it) } ?: "the end"}. " +
                    "You need ${SlotFormat.minutes(b.neededMinutes)} online in the slot to get the waiting amount of ${rs(b.waitingAmount)}. " +
                    "Going offline now can lose it."
            )
        },
        confirmButton = { Button(onClick = onStay, colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)) { Text("Stay online") } },
        dismissButton = { TextButton(onClick = onGoOffline) { Text("Go offline", color = Red) } }
    )
}

// ---------------------------------------------------------------------------------------------- full screen

/** The Slots screen opened from the dashboard, with its data from the view model. */
@Composable
fun SlotsDialog(viewModel: MainViewModel, onClose: () -> Unit) {
    val board by viewModel.shiftBoard.collectAsState()
    val error by viewModel.shiftBoardError.collectAsState()
    val busy by viewModel.shiftBusy.collectAsState()
    val work by viewModel.workStatus.collectAsState()
    LaunchedEffect(Unit) { while (true) { viewModel.refreshShiftBoard(); delay(60_000) } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SlotsScreen(
            board = board,
            error = error,
            busyId = busy,
            depositDue = work?.depositDue == true,
            depositAmount = work?.depositAmount ?: 0.0,
            now = rememberNow(),
            onClose = onClose,
            onRefresh = { viewModel.refreshShiftBoard() },
            onBook = { viewModel.bookShift(it) },
            onCancel = { viewModel.cancelShift(it) }
        )
    }
}

/** Stateless Slots screen: book, my slots, history. */
@Composable
fun SlotsScreen(
    board: ShiftBoard?,
    error: String?,
    busyId: String?,
    depositDue: Boolean,
    depositAmount: Double,
    now: Long,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onBook: (ShiftOffer) -> Unit,
    onCancel: (ShiftBooking) -> Unit,
    initialTab: Int = 0
) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    var confirmBook by remember { mutableStateOf<ShiftOffer?>(null) }
    var confirmCancel by remember { mutableStateOf<ShiftBooking?>(null) }

    Surface(Modifier.fillMaxSize().testTag("slots_screen"), color = Color(0xFFF8FAFC)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Delivery slots", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Refresh") }
            }
            val mine = board?.bookings.orEmpty()
            TabRow(
                selectedTabIndex = tab, containerColor = Color.White, contentColor = Indigo,
                indicator = { pos -> TabRowDefaults.SecondaryIndicator(with(TabRowDefaults) { Modifier.tabIndicatorOffset(pos[tab]) }, color = Indigo) }
            ) {
                listOf("Book", "My slots" + if (mine.isNotEmpty()) " (${mine.size})" else "", "History").forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal, maxLines = 1) })
                }
            }
            when {
                board == null && error != null -> Message(Icons.Filled.CloudOff, "Slots could not load", error, onRefresh)
                board == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Indigo) }
                tab == 0 -> BookTab(board, busyId, depositDue, depositAmount, now, onAsk = { confirmBook = it })
                tab == 1 -> MyTab(board, busyId, now, onCancel = { confirmCancel = it }, onBrowse = { tab = 0 })
                else -> HistoryTab(board)
            }
        }
    }

    confirmBook?.let { o ->
        val freeTill = o.startsAtMillis?.minus(((board?.rules?.cancelHours ?: 4.0) * 3_600_000L).toLong())
        AlertDialog(
            onDismissRequest = { confirmBook = null },
            title = { Text("Book ${o.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${SlotFormat.dayLabel(o.date, now)}, ${SlotFormat.time12(o.startTime)} – ${SlotFormat.time12(o.endTime)}", fontWeight = FontWeight.Bold)
                    RuleLine(Icons.Filled.Bolt, "You get orders before partners without a slot.")
                    RuleLine(Icons.Filled.Savings, "Waiting amount ${rs(o.waitingAmount)}: if your trip pay in the slot is less, Sndmart adds the rest. Incentives are extra.")
                    RuleLine(Icons.Filled.Timer, "Stay online ${board?.rules?.minOnlinePct ?: 90}% of the slot and ${missRule(board?.rules?.maxMissed ?: 0)}.")
                    RuleLine(
                        Icons.Filled.EventBusy,
                        (freeTill?.let { "Free cancel till ${SlotFormat.dayClock(it, now)}. " } ?: "") +
                            "Later: ${rs(o.penaltyAmount)} penalty. After the start you must complete the slot; not coming = ${rs(o.penaltyAmount)} penalty."
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onBook(o); confirmBook = null }, colors = ButtonDefaults.buttonColors(containerColor = Indigo), modifier = Modifier.testTag("confirm_book_slot")) { Text("Book slot") }
            },
            dismissButton = { TextButton(onClick = { confirmBook = null }) { Text("Not now") } }
        )
    }

    confirmCancel?.let { b ->
        val penalty = b.penaltyIfCancelled(now)
        AlertDialog(
            onDismissRequest = { confirmCancel = null },
            icon = { Icon(Icons.Filled.EventBusy, null, tint = if (penalty > 0) Red else Indigo) },
            title = { Text("Cancel ${b.name}?") },
            text = {
                Text(
                    if (penalty > 0) "It is less than ${SlotFormat.rupees(board?.rules?.cancelHours ?: 4.0)} hours before the start, so ${rs(penalty)} penalty will be cut from your wallet."
                    else "Free cancel: no penalty. ${b.freeCancelUntilMillis?.let { "(Free till ${SlotFormat.dayClock(it, now)}.)" } ?: ""}"
                )
            },
            confirmButton = {
                Button(onClick = { onCancel(b); confirmCancel = null }, colors = ButtonDefaults.buttonColors(containerColor = if (penalty > 0) Red else Indigo)) {
                    Text(if (penalty > 0) "Cancel and pay ${rs(penalty)}" else "Yes, cancel")
                }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = null }) { Text("Keep slot") } }
        )
    }
}

@Composable
private fun RuleLine(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = Indigo, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp, color = Ink)
    }
}

@Composable
private fun RulesCard(r: ShiftRules) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(IndigoSoft).border(1.dp, IndigoLine, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("How slots work", fontWeight = FontWeight.ExtraBold, color = Indigo)
        RuleLine(Icons.Filled.Bolt, "Booked partners get new orders first.")
        RuleLine(Icons.Filled.Savings, "Waiting amount: you get the bigger of your trip pay in the slot and the waiting amount. Incentives are extra.")
        RuleLine(Icons.Filled.Timer, "To get it: online ${r.minOnlinePct}% of the slot, and ${missRule(r.maxMissed)}.")
        RuleLine(Icons.Filled.EventBusy, "Free cancel up to ${SlotFormat.rupees(r.cancelHours)} hours before the start. Later, or not coming, = the slot's penalty.")
    }
}

@Composable
private fun BookTab(board: ShiftBoard, busyId: String?, depositDue: Boolean, depositAmount: Double, now: Long, onAsk: (ShiftOffer) -> Unit) {
    val dates = board.dates
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = date?.takeIf { it in dates } ?: dates.firstOrNull()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (depositDue) item {
            Banner(Icons.Filled.Lock, "Pay your security deposit of ${rs(depositAmount)} first. Then you can book slots.", AmberSoft, AmberDark)
        }
        item { RulesCard(board.rules) }
        if (dates.isEmpty()) {
            item { EmptyCard(Icons.Filled.Event, "No slots open right now", "Your city team adds slots here. You get a notification when new slots open.") }
        } else {
            item {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dates.forEach { d ->
                        val on = d == selected
                        val count = board.slotsOn(d).count { it.isMine }
                        FilterChip(
                            selected = on,
                            onClick = { date = d },
                            label = { Text(SlotFormat.dayLabel(d, now) + if (count > 0) " ✓" else "", fontWeight = if (on) FontWeight.Bold else FontWeight.Normal) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Indigo, selectedLabelColor = Color.White)
                        )
                    }
                }
            }
            items(board.slotsOn(selected.orEmpty()), key = { it.slotId + it.date }) { o ->
                OfferCard(o, busy = busyId == o.slotId + o.date, clash = o.overlaps(board.bookings), locked = depositDue, onBook = { onAsk(o) })
            }
        }
    }
}

@Composable
private fun OfferCard(o: ShiftOffer, busy: Boolean, clash: Boolean, locked: Boolean, onBook: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("slot_offer_${o.slotId}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (o.isMine) Indigo else Line)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(o.name, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${SlotFormat.time12(o.startTime)} – ${SlotFormat.time12(o.endTime)}", fontWeight = FontWeight.SemiBold, color = Muted, fontSize = 13.sp)
                }
                SeatsPill(o)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AmountBox("Waiting amount", rs(o.waitingAmount), GreenSoft, Green, Modifier.weight(1f))
                AmountBox("Late cancel / no-show", rs(o.penaltyAmount), RedSoft, Red, Modifier.weight(1f))
            }
            when {
                o.isMine -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(IndigoSoft).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = Indigo)
                    Spacer(Modifier.width(8.dp))
                    Text("Booked by you. See My slots to cancel.", color = Indigo, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                else -> Button(
                    onClick = onBook,
                    enabled = !busy && !o.isFull && !clash && !locked,
                    modifier = Modifier.fillMaxWidth().height(46.dp).testTag("book_slot_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Indigo)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    else Text(
                        when {
                            o.isFull -> "Slot full"
                            clash -> "You have another slot at this time"
                            locked -> "Pay deposit to book"
                            else -> "Book this slot"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun SeatsPill(o: ShiftOffer) {
    val (bg, fg, text) = when {
        o.isMine -> Triple(IndigoSoft, Indigo, "Booked")
        o.isFull -> Triple(RedSoft, Red, "Full")
        o.seatsLeft == 1 -> Triple(AmberSoft, AmberDark, "1 place left")
        else -> Triple(GreenSoft, Green, "${o.seatsLeft} of ${o.maxPartners} left")
    }
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(text, color = fg, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun AmountBox(label: String, value: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, fontSize = 11.sp, color = fg, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = 18.sp, color = fg, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun MyTab(board: ShiftBoard, busyId: String?, now: Long, onCancel: (ShiftBooking) -> Unit, onBrowse: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (board.bookings.isEmpty()) {
            item { EmptyCard(Icons.Filled.EventAvailable, "No slots booked", "Book a slot to get orders first and a waiting amount.", "Book a slot", onBrowse) }
        } else items(board.bookings, key = { it.id }) { b -> BookingCard(b, busy = busyId == b.id, now = now, onCancel = { onCancel(b) }) }
    }
}

@Composable
private fun BookingCard(b: ShiftBooking, busy: Boolean, now: Long, onCancel: () -> Unit) {
    val running = b.isRunning(now)
    Card(
        modifier = Modifier.fillMaxWidth().testTag("slot_booking_${b.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (running) Indigo else Line)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(b.name, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = Ink)
                    Text(
                        "${b.startsAtMillis?.let { SlotFormat.dayClock(it, now) } ?: b.date} – ${b.endsAtMillis?.let { SlotFormat.clock(it) } ?: ""}",
                        color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Surface(color = if (running) Indigo else IndigoSoft, shape = RoundedCornerShape(50)) {
                    Text(
                        if (running) "Running" else b.startsAtMillis?.let { "in " + SlotFormat.until(it, now) } ?: "Booked",
                        color = if (running) Color.White else Indigo, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            Text("Waiting amount ${rs(b.waitingAmount)} · Penalty ${rs(b.penaltyAmount)}", fontSize = 13.sp, color = Ink)
            if (running) {
                Text(
                    "Online ${SlotFormat.minutes(b.onlineMinutes)} of ${SlotFormat.minutes(b.neededMinutes)} needed · Missed ${b.missedOffers}" + (if (b.maxMissed > 0) " of ${b.maxMissed} allowed" else " (none allowed)") + " · Trip pay ${rs(b.slotEarnings)}",
                    fontSize = 12.sp, color = Muted
                )
                Banner(Icons.Filled.Info, "The slot has started. You have to complete it: stay online and accept orders.", IndigoSoft, Indigo)
            } else {
                val penalty = b.penaltyIfCancelled(now)
                Text(
                    if (penalty > 0) "Cancel now costs ${rs(penalty)} (less than the free-cancel time left)."
                    else b.freeCancelUntilMillis?.let { "Free cancel till ${SlotFormat.dayClock(it, now)}." } ?: "",
                    fontSize = 12.sp, color = if (penalty > 0) Red else Green, fontWeight = FontWeight.SemiBold
                )
                if (b.canCancel(now)) OutlinedButton(
                    onClick = onCancel,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("cancel_slot_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (penalty > 0) Red else Line)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(if (penalty > 0) "Cancel slot (${rs(penalty)} penalty)" else "Cancel slot (free)", color = if (penalty > 0) Red else Ink, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(board: ShiftBoard) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (board.history.isEmpty()) item { EmptyCard(Icons.Filled.History, "No past slots", "Your finished and cancelled slots appear here with what you got.") }
        else items(board.history, key = { it.id }) { HistoryCard(it) }
    }
}

@Composable
private fun HistoryCard(b: ShiftBooking) {
    val (label, fg, bg) = when (b.status) {
        "completed" -> Triple("Completed", Green, GreenSoft)
        "no_show" -> Triple("No-show", Red, RedSoft)
        "late_cancelled" -> Triple("Late cancel", AmberDark, AmberSoft)
        "admin_cancelled" -> Triple("Cancelled by Sndmart", Muted, Color(0xFFF1F5F9))
        else -> Triple("Cancelled", Muted, Color(0xFFF1F5F9))
    }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(b.name, fontWeight = FontWeight.Bold, color = Ink)
                    Text(
                        "${b.startsAtMillis?.let { SlotFormat.dayClock(it) } ?: b.date} – ${b.endsAtMillis?.let { SlotFormat.clock(it) } ?: ""}",
                        fontSize = 12.sp, color = Muted
                    )
                }
                Surface(color = bg, shape = RoundedCornerShape(50)) {
                    Text(label, color = fg, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
            }
            if (b.status == "completed" || b.status == "no_show") {
                Text("Online ${SlotFormat.minutes(b.onlineMinutes)} of ${SlotFormat.minutes(b.neededMinutes)} · Missed ${b.missedOffers} · Trip pay ${rs(b.slotEarnings)}", fontSize = 12.sp, color = Muted)
            }
            if (b.guaranteePaid > 0) Text("Waiting top-up +${rs(b.guaranteePaid)} added to your wallet", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (b.penaltyCharged > 0) Text("Penalty −${rs(b.penaltyCharged)} cut from your wallet", color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            b.resultNote?.let { Text(it, fontSize = 12.sp, color = Muted) }
        }
    }
}

@Composable
private fun Banner(icon: ImageVector, text: String, bg: Color, fg: Color) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun EmptyCard(icon: ImageVector, title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, null, tint = Color(0xFF94A3B8), modifier = Modifier.size(40.dp))
        Text(title, fontWeight = FontWeight.Bold, color = Ink)
        Text(body, fontSize = 13.sp, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(4.dp))
            Button(onClick = onAction, colors = ButtonDefaults.buttonColors(containerColor = Indigo)) { Text(action) }
        }
    }
}

@Composable
private fun Message(icon: ImageVector, title: String, body: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        EmptyCard(icon, title, body, "Try again", onRetry)
    }
}
