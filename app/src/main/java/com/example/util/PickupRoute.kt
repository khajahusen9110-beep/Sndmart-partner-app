package com.example.util

import com.example.data.model.DeliveryAssignment
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Distance in km between two points on the earth. */
fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val r = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLng = Math.toRadians(lng2 - lng1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
    return 2 * r * asin(sqrt(a))
}

/** One stop of a rider's trip with how far it is from the point before it. */
data class RouteStop(val assignment: DeliveryAssignment, val kmFromPrevious: Double)

/**
 * The order to collect a customer's several shops in: the rider goes to the NEAREST shop first, then to the shop nearest to that one,
 * and so on; the customer comes last. [start] is where the rider is now. Shops already picked up are not part of the route.
 */
fun planPickupRoute(startLat: Double, startLng: Double, pickups: List<DeliveryAssignment>): List<RouteStop> {
    val left = pickups.toMutableList()
    val out = ArrayList<RouteStop>(left.size)
    var lat = startLat
    var lng = startLng
    while (left.isNotEmpty()) {
        val next = left.minByOrNull { distanceKm(lat, lng, it.storeLat, it.storeLng) }!!
        out += RouteStop(next, distanceKm(lat, lng, next.storeLat, next.storeLng))
        lat = next.storeLat; lng = next.storeLng
        left.remove(next)
    }
    return out
}

/** Whether the rider already has this shop's order in hand. */
fun isPickedUp(a: DeliveryAssignment) = a.status in setOf("picked_up", "out_for_delivery", "arrived_drop", "delivered")


/** The live shops of the trip [current] belongs to (including [current]); just [current] for a single order. */
fun tripAssignments(current: DeliveryAssignment, all: List<DeliveryAssignment>): List<DeliveryAssignment> {
    val gid = current.orders?.groupId ?: return listOf(current)
    val mine = all.filter { it.orders?.groupId == gid && it.status !in setOf("cancelled", "rejected") }
    return if (mine.any { it.id == current.id }) mine else mine + current
}

/**
 * The OTHER shops of the trip that the rider still has to collect, the nearest first (from [startLat]/[startLng]).
 * Empty for a single order and once every shop is collected.
 */
fun remainingPickups(current: DeliveryAssignment, all: List<DeliveryAssignment>, startLat: Double, startLng: Double): List<DeliveryAssignment> {
    val left = tripAssignments(current, all).filter { it.id != current.id && !isPickedUp(it) }
    return planPickupRoute(startLat, startLng, left).map { it.assignment }
}

/**
 * Cash the rider must collect in all for a trip (one order works too): only unpaid cash-on-delivery orders count, and an order
 * whose advance is already paid owes only the rest. This is the amount of the ONE QR shown for the whole trip.
 */
fun tripCashTotal(trip: List<DeliveryAssignment>): Double =
    trip.filter { (it.orders?.paymentMethod ?: it.paymentMode).lowercase() in setOf("cash", "cod") && !it.paymentStatus.equals("paid", ignoreCase = true) && it.orders?.paymentStatus?.equals("paid", ignoreCase = true) != true }
        .sumOf { o -> (if (o.orders?.advanceState == "paid") o.orders.codAmount else null) ?: o.orders?.totalAmount ?: o.totalAmount }
