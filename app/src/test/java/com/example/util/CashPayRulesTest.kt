package com.example.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CashPayRulesTest {
    @Test fun smallestPaymentIsOneHundredRupees() {
        assertEquals(100.0, minCashPayment(1500.0), 0.001)
    }

    @Test fun whenLessThanHundredIsHeldAllOfItIsTheMinimum() {
        assertEquals(60.0, minCashPayment(60.0), 0.001)
        assertNull(cashPaymentError(60.0, 60.0))
    }

    @Test fun anyAmountFromHundredToTheCashHeldIsFine() {
        assertNull(cashPaymentError(100.0, 1500.0))
        assertNull(cashPaymentError(777.5, 1500.0))
        assertNull(cashPaymentError(1500.0, 1500.0))
    }

    @Test fun tooSmallTooBigOrEmptyIsRefused() {
        assertNotNull(cashPaymentError(99.0, 1500.0))
        assertNotNull(cashPaymentError(1500.5, 1500.0))
        assertNotNull(cashPaymentError(null, 1500.0))
        assertNotNull(cashPaymentError(100.0, 0.0))
    }

    @Test fun blockedPartnerNeedsOnlyEnoughToGetBelowTheLimit() {
        // holds 2,100 with a 2,000 limit: paying 101 leaves 1,999, which is below the limit
        assertEquals(101.0, amountToReopen(2100.0, 2000.0)!!, 0.001)
        // exactly at the limit: even 1 rupee would do, but the smallest payment is 100
        assertEquals(100.0, amountToReopen(2000.0, 2000.0)!!, 0.001)
        // far above: pay the difference plus one
        assertEquals(1001.0, amountToReopen(3000.0, 2000.0)!!, 0.001)
    }

    @Test fun notBlockedOrNoLimitMeansNothingToReopen() {
        assertNull(amountToReopen(1500.0, 2000.0))
        assertNull(amountToReopen(5000.0, null))
    }

    @Test fun reopeningNeverAsksForMoreThanIsHeld() {
        // holds 60 with a 50 limit: the smallest payment (all of it, 60) is what is asked, never more than is held
        assertEquals(60.0, amountToReopen(60.0, 50.0)!!, 0.001)
        // holds 120 with a 100 limit: 21 would be enough, but the smallest payment is 100 (which leaves 20, below the limit)
        assertEquals(100.0, amountToReopen(120.0, 100.0)!!, 0.001)
    }

    @Test fun typedAmountRoundsUpToPaise() {
        assertEquals(250.13, roundRupees(250.125), 0.0001)
        assertEquals(250.0, roundRupees(250.0), 0.0001)
    }
}
