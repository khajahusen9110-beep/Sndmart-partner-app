package com.example.util

import kotlin.math.ceil
import kotlin.math.floor

/** The smallest amount of cash a partner can hand over in one payment (when less cash is held, all of it). */
const val MIN_CASH_PAYMENT = 100.0

/** The smallest payment allowed now: Rs 100, or everything when the partner holds less than that. */
fun minCashPayment(cashInHand: Double): Double = minOf(MIN_CASH_PAYMENT, cashInHand.coerceAtLeast(0.0))

/** A short message when [amount] cannot be paid, or null when it is fine (the server checks the same rules). */
fun cashPaymentError(amount: Double?, cashInHand: Double): String? {
    fun money(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else "%.2f".format(d)
    return when {
        cashInHand <= 0.0 -> "You have no cash to pay"
        amount == null || amount.isNaN() -> "Enter the amount"
        amount < minCashPayment(cashInHand) - 0.0001 -> "Smallest amount is ₹${money(minCashPayment(cashInHand))}"
        amount > cashInHand + 0.0001 -> "You hold only ₹${money(cashInHand)}"
        else -> null
    }
}

/**
 * For a partner who is blocked (cash in hand at or above the limit): the smallest whole-rupee payment that brings the cash below
 * the limit, so the app opens again. Null when there is no limit or the partner is not blocked.
 */
fun amountToReopen(cashInHand: Double, limit: Double?): Double? {
    if (limit == null || cashInHand < limit) return null
    val needed = floor(cashInHand - limit) + 1.0
    return minOf(cashInHand, maxOf(needed, minCashPayment(cashInHand)))
}

/** Rounds a typed amount to paise. */
fun roundRupees(amount: Double): Double = ceil(amount * 100.0 - 1e-9) / 100.0
