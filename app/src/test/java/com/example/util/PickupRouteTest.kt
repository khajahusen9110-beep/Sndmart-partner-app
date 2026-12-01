package com.example.util

import com.example.data.model.DeliveryAssignment
import com.example.data.model.OrderDbModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickupRouteTest {
    private fun shop(id: String, lat: Double, lng: Double) = DeliveryAssignment(id = id, storeName = id, storeLat = lat, storeLng = lng)

    @Test fun nearestShopFirstThenTheNextNearest() {
        val a = shop("A", 0.0, 0.10)
        val b = shop("B", 0.0, 0.05)
        val c = shop("C", 0.0, 0.20)
        val route = planPickupRoute(0.0, 0.0, listOf(a, c, b))
        assertEquals(listOf("B", "A", "C"), route.map { it.assignment.id })
        assertTrue(route[0].kmFromPrevious < route[2].kmFromPrevious + route[1].kmFromPrevious)
    }

    @Test fun routeStartsFromTheRidersOwnPlace() {
        val west = shop("W", 0.0, -0.05)
        val east = shop("E", 0.0, 0.30)
        assertEquals("W", planPickupRoute(0.0, -0.2, listOf(east, west)).first().assignment.id)
        assertEquals("E", planPickupRoute(0.0, 0.4, listOf(east, west)).first().assignment.id)
    }

    @Test fun nothingToCollectGivesAnEmptyRoute() {
        assertTrue(planPickupRoute(0.0, 0.0, emptyList()).isEmpty())
    }

    @Test fun pickedUpShopsAreRecognised() {
        assertTrue(isPickedUp(DeliveryAssignment(id = "x", status = "picked_up")))
        assertTrue(!isPickedUp(DeliveryAssignment(id = "x", status = "accepted")))
    }

    // ---- multi-shop trip: one shop at a time, one QR for the total -------------------------------------------
    private fun tripShop(id: String, lng: Double, status: String = "accepted", pay: String = "cash", total: Double = 100.0,
                         paid: String = "pending", advance: String? = null, cod: Double? = null, group: String? = "G1") =
        DeliveryAssignment(
            id = id, storeName = id, storeLat = 0.0, storeLng = lng, status = status, totalAmount = total, paymentMode = pay.uppercase(), paymentStatus = paid,
            orders = OrderDbModel(id = "o_$id", groupId = group, paymentMethod = pay, paymentStatus = paid, totalAmount = total, advanceState = advance, codAmount = cod)
        )

    @Test fun aSingleOrderIsItsOwnTrip() {
        val one = DeliveryAssignment(id = "S", orders = OrderDbModel(id = "o", groupId = null))
        assertEquals(listOf("S"), tripAssignments(one, listOf(one)).map { it.id })
        assertTrue(remainingPickups(one, listOf(one), 0.0, 0.0).isEmpty())
    }

    @Test fun tripHasOnlyItsOwnLiveShops() {
        val a = tripShop("A", 0.1); val b = tripShop("B", 0.2)
        val gone = tripShop("X", 0.3, status = "cancelled")
        val other = tripShop("Z", 0.4, group = "G2")
        assertEquals(setOf("A", "B"), tripAssignments(a, listOf(a, b, gone, other)).map { it.id }.toSet())
    }

    @Test fun nextShopIsTheNearestOneNotYetCollected() {
        val a = tripShop("A", 0.30, status = "picked_up"); val b = tripShop("B", 0.20); val c = tripShop("C", 0.05)
        // the rider just collected A and stands near it: B is nearer than C
        assertEquals(listOf("B", "C"), remainingPickups(a, listOf(a, b, c), 0.0, 0.30).map { it.id })
    }

    @Test fun nothingLeftOnceEveryShopIsCollected() {
        val a = tripShop("A", 0.1, status = "picked_up"); val b = tripShop("B", 0.2, status = "picked_up")
        assertTrue(remainingPickups(b, listOf(a, b), 0.0, 0.0).isEmpty())
    }

    @Test fun oneQrAddsUpEveryUnpaidCashOrderOfTheTrip() {
        val a = tripShop("A", 0.1, total = 192.0); val b = tripShop("B", 0.2, total = 44.0)
        assertEquals(236.0, tripCashTotal(listOf(a, b)), 0.001)
    }

    @Test fun advancePaidOrderOwesOnlyTheRest() {
        val a = tripShop("A", 0.1, total = 192.0, advance = "paid", cod = 142.0); val b = tripShop("B", 0.2, total = 44.0)
        assertEquals(186.0, tripCashTotal(listOf(a, b)), 0.001)
    }

    @Test fun paidOrOnlineOrdersAreNotCollectedAgain() {
        val a = tripShop("A", 0.1, total = 192.0, paid = "paid"); val b = tripShop("B", 0.2, total = 44.0, pay = "upi")
        assertEquals(0.0, tripCashTotal(listOf(a, b)), 0.001)
    }
}
