package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DeliveryAssignment
import com.example.util.isPickedUp
import com.example.util.planPickupRoute
import com.example.util.tripAssignments

/**
 * A customer who ordered from several shops at once: one rider takes all of them, ONE SHOP AT A TIME.
 * This is only a small progress strip ("Shop 2 of 3", a tick for every shop already collected); the details of a shop (address,
 * call, items, bag photo) are on that shop's own page, which opens by itself after the previous shop's pickup is confirmed.
 * Nothing about the other shops is shown in full, so nothing gets mixed up.
 */
@Composable
fun TripProgressCard(
    current: DeliveryAssignment,
    all: List<DeliveryAssignment>,
    partnerLat: Double,
    partnerLng: Double,
    modifier: Modifier = Modifier
) {
    val trip = tripAssignments(current, all)
    if (trip.size < 2) return
    val collected = trip.filter { isPickedUp(it) }
    val toCollect = planPickupRoute(partnerLat, partnerLng, trip.filter { !isPickedUp(it) }).map { it.assignment }
    val ordered = collected + toCollect
    val purple = Color(0xFF5B21B6)
    val title = when {
        toCollect.isEmpty() -> "All ${trip.size} shops collected. Now go to the customer"
        isPickedUp(current) -> "${collected.size} of ${trip.size} shops collected. ${toCollect.size} more to go"
        else -> "Shop ${collected.size + 1} of ${trip.size}"
    }
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFFEDE9FE), modifier = modifier.fillMaxWidth().testTag("trip_progress")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = purple)
            ordered.forEach { a ->
                val mark = when {
                    isPickedUp(a) -> "✓"
                    a.id == current.id -> "●"
                    else -> "○"
                }
                Text(
                    "$mark  ${a.storeName}",
                    fontSize = 13.sp,
                    fontWeight = if (a.id == current.id) FontWeight.Bold else FontWeight.Normal,
                    color = if (isPickedUp(a)) Color(0xFF6B7280) else Color(0xFF1F2937)
                )
            }
            Text("One delivery code at the customer's door (and one photo, if your city asks) completes all the orders.", fontSize = 11.sp, color = Color(0xFF6B7280))
        }
    }
}
