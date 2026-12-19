package com.example.util

import com.example.data.model.IncentiveStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Targets add up: 5 orders = +50, 8 = +80, 12 = +120 pays 250 by the 12th order.
 * The server sends each target's own "amount" and the running total as "bonus"; an older server sends only the total.
 * Robolectric: org.json is Android's.
 */
@RunWith(RobolectricTestRunner::class)
class IncentiveSlabsTest {
    private fun slab(min: Int, bonus: Int, reached: Boolean, amount: Int? = null) =
        """{"min_deliveries":$min,"bonus":$bonus,"reached":$reached${if (amount != null) ",\"amount\":$amount" else ""}}"""

    @Test fun newServerSendsOwnAmountAndRunningTotal() {
        val s = IncentiveStatus.from(JSONObject("""{"enabled":true,"today_deliveries":9,"targets_add_up":true,
            "slabs":[${slab(5, 50, true, 50)},${slab(8, 130, true, 80)},${slab(12, 250, false, 120)}],
            "weekly":{"deliveries":40,"slabs":[${slab(30, 300, true, 300)},${slab(50, 700, false, 400)},${slab(80, 1500, false, 800)}]}}"""))
        assertEquals(listOf(50.0, 80.0, 120.0), s.slabs.map { it.amount })
        assertEquals(listOf(50.0, 130.0, 250.0), s.slabs.map { it.bonus })
        assertEquals(250.0, s.slabs.sumOf { it.amount }, 0.0)
        assertTrue(s.slabs[1].reached); assertFalse(s.slabs[2].reached)
        val w = s.weekly!!
        assertEquals(listOf(300.0, 400.0, 800.0), w.slabs.map { it.amount })
        assertEquals(1500.0, w.slabs.last().bonus, 0.0)
    }

    @Test fun olderServerSendsOnlyTotals() {
        // Before the change the server sent totals only (50, 160, 360): each target's own extra is the difference.
        val s = IncentiveStatus.from(JSONObject("""{"enabled":true,"today_deliveries":3,
            "slabs":[${slab(5, 50, false)},${slab(8, 160, false)},${slab(12, 360, false)}],
            "weekly":{"deliveries":3,"slabs":[${slab(60, 600, false)}]}}"""))
        assertEquals(listOf(50.0, 110.0, 200.0), s.slabs.map { it.amount })
        assertEquals(listOf(50.0, 160.0, 360.0), s.slabs.map { it.bonus })
        assertEquals(listOf(600.0), s.weekly!!.slabs.map { it.amount })
    }

    @Test fun noSlabsAndDisabled() {
        assertTrue(IncentiveStatus.from(JSONObject("""{"enabled":true}""")).slabs.isEmpty())
        assertFalse(IncentiveStatus.from(JSONObject("""{"enabled":false,"slabs":[${slab(5, 50, false, 50)}]}""")).enabled)
    }
}
