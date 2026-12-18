package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import com.example.util.amountToReopen
import com.example.util.cashPaymentError
import com.example.util.minCashPayment
import androidx.compose.ui.unit.dp
import com.example.data.model.CashStatus
import com.example.ui.theme.EmeraldPrimary
import kotlinx.coroutines.delay
import java.util.Locale

private fun rupees(amount: Double): String =
    if (amount % 1.0 == 0.0) amount.toLong().toString() else String.format(Locale.US, "%.2f", amount)

/** upi://pay link for the city's settlement UPI ID, prefilled with the amount. */
internal fun upiPayUri(upiId: String, payeeName: String?, amount: Double): Uri =
    Uri.Builder()
        .scheme("upi")
        .authority("pay")
        .appendQueryParameter("pa", upiId)
        .appendQueryParameter("pn", payeeName?.takeIf { it.isNotBlank() } ?: "Sndmart")
        .appendQueryParameter("am", String.format(Locale.US, "%.2f", amount))
        .appendQueryParameter("cu", "INR")
        .appendQueryParameter("tn", "Sndmart COD cash settlement")
        .build()

private fun openUpiApp(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with UPI")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: Exception) {
        Toast.makeText(context, "No UPI app found. Pay to the UPI ID manually.", Toast.LENGTH_LONG).show()
    }
}

private fun copyToClipboard(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("UPI ID", text))
    Toast.makeText(context, "UPI ID copied", Toast.LENGTH_SHORT).show()
}

/**
 * Shown instead of the app while the partner's COD cash is at the city limit (after any
 * accepted delivery is finished). Opens again once the city admin verifies the settlement.
 */
@Composable
fun CashSettlementScreen(
    status: CashStatus,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onSubmit: (String, Double, (Boolean) -> Unit) -> Unit,
    onPayOnline: (Double) -> Unit,
    onSignOut: () -> Unit
) {
    // Picks up the admin's verification without the partner doing anything.
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            onRefresh()
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
                .testTag("cash_settlement_screen"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))
            Icon(
                Icons.Default.AccountBalanceWallet,
                contentDescription = null,
                tint = EmeraldPrimary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Settle your cash to continue",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "You are holding ₹${rupees(status.cashInHand)} of cash-on-delivery money" +
                    (status.cashLimit?.let { ", your limit is ₹${rupees(it)}" } ?: "") +
                    ". Pay it to Sndmart by UPI. You can pay any amount from ₹100: the app opens again by itself once your cash is below the limit." +
                    (codLimitRule(status)?.let { "\n\n$it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(20.dp))
            CashSettlementPanel(status = status, isLoading = isLoading, onSubmit = onSubmit, onPayOnline = onPayOnline)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRefresh, enabled = !isLoading) { Text("Check status") }
                TextButton(onClick = onSignOut) { Text("Log out") }
            }
        }
    }
}

/** Amount, UPI payment and UTR entry; also used from the Earnings screen. */
@Composable
fun CashSettlementPanel(
    status: CashStatus,
    isLoading: Boolean,
    onSubmit: (String, Double, (Boolean) -> Unit) -> Unit,
    onPayOnline: (Double) -> Unit
) {
    val context = LocalContext.current
    val last = status.lastSettlement
    val upiId = status.settlementUpiId
    // The partner may pay ANY part of the cash he holds (smallest ₹100), not only all of it.
    var amountText by rememberSaveable(status.cashInHand) { mutableStateOf(rupees(status.cashInHand)) }
    val entered = amountText.trim().toDoubleOrNull()
    val amountError = cashPaymentError(entered, status.cashInHand)
    val amount = if (amountError == null) entered ?: 0.0 else 0.0

    when {
        status.awaitingVerification -> InfoCard(
            icon = { Icon(Icons.Default.HourglassTop, contentDescription = null, tint = EmeraldPrimary) },
            title = "Waiting for verification",
            message = "Settlement of ₹${rupees(status.pendingSettlement)}" +
                (last?.utr?.let { " (UTR $it)" } ?: "") +
                " is with your city admin. The app opens as soon as it is verified."
        )

        upiId == null -> Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AmountPicker(status = status, text = amountText, onText = { amountText = it }, error = amountError)
                Button(
                    onClick = { onPayOnline(amount) },
                    enabled = !isLoading && amount > 0.0,
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                    modifier = Modifier.fillMaxWidth().testTag("pay_online")
                ) { Text("Pay ₹${rupees(amount)} now (PhonePe / GPay / Paytm)", fontWeight = FontWeight.Bold) }
                Text(
                    "Instant: the app opens by itself as soon as the payment goes through.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }

        else -> {
            var utr by rememberSaveable { mutableStateOf("") }
            if (last?.status == "rejected") {
                InfoCard(
                    icon = { Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    title = "Last settlement was rejected",
                    message = (last.utr?.let { "UTR $it. " } ?: "") +
                        (last.note?.takeIf { it.isNotBlank() } ?: "Check the payment and submit again.")
                )
                Spacer(Modifier.height(12.dp))
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AmountPicker(status = status, text = amountText, onText = { amountText = it }, error = amountError)
                    Button(
                        onClick = { onPayOnline(amount) },
                        enabled = !isLoading && amount > 0.0,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pay_online")
                    ) { Text("Pay ₹${rupees(amount)} now (PhonePe / GPay / Paytm)", fontWeight = FontWeight.Bold) }
                    Text(
                        "Instant: the app opens by itself as soon as the payment goes through. No UTR or admin approval needed.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    HorizontalDivider()
                    Text("Paid to the UPI ID directly? Enter the UTR below for your city admin to verify.", style = MaterialTheme.typography.labelMedium)
                    Text("Pay to", style = MaterialTheme.typography.labelMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(upiId, fontWeight = FontWeight.Bold)
                            status.settlementUpiName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        IconButton(onClick = { copyToClipboard(context, upiId) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy UPI ID")
                        }
                    }
                    Button(
                        onClick = { openUpiApp(context, upiPayUri(upiId, status.settlementUpiName, amount)) },
                        enabled = amount > 0.0,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pay_with_upi")
                    ) { Text("1. Pay ₹${rupees(amount)} to this UPI ID", fontWeight = FontWeight.Bold) }
                    OutlinedTextField(
                        value = utr,
                        onValueChange = { input -> utr = input.filter { it.isLetterOrDigit() }.uppercase().take(35) },
                        label = { Text("2. UPI transaction ID (UTR)") },
                        placeholder = { Text("12-digit number from your UPI app") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("utr_input")
                    )
                    Button(
                        onClick = { onSubmit(utr, amount) { ok -> if (ok) utr = "" } },
                        enabled = !isLoading && utr.length >= 6 && amount > 0.0,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("submit_settlement")
                    ) { Text("3. Submit for verification") }
                    Text(
                        "Pay the exact amount, then copy the UTR / transaction ID from your UPI app's payment " +
                            "details. Your city admin checks it before the app opens again.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }
}

/** The amount the partner pays: any part of the cash he holds (smallest ₹100), with one-tap "all" and "minimum to reopen the app". */
@Composable
private fun AmountPicker(status: CashStatus, text: String, onText: (String) -> Unit, error: String?) {
    val reopen = amountToReopen(status.cashInHand, status.cashLimit)
    Text("Amount to pay", style = MaterialTheme.typography.labelMedium)
    OutlinedTextField(
        value = text,
        onValueChange = { input -> onText(input.filter { it.isDigit() || it == '.' }.take(9)) },
        prefix = { Text("₹") },
        singleLine = true,
        isError = error != null,
        supportingText = { Text(error ?: "Any amount from ₹${rupees(minCashPayment(status.cashInHand))} to ₹${rupees(status.cashInHand)}") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().testTag("settlement_amount_input")
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { onText(rupees(status.cashInHand)) }, modifier = Modifier.weight(1f).testTag("pay_all")) {
            Text("All ₹${rupees(status.cashInHand)}", maxLines = 1)
        }
        if (reopen != null && reopen < status.cashInHand) {
            OutlinedButton(onClick = { onText(rupees(reopen)) }, modifier = Modifier.weight(1f).testTag("pay_minimum")) {
                Text("Minimum ₹${rupees(reopen)}", maxLines = 1)
            }
        }
    }
    if (reopen != null) {
        Text(
            "Pay ₹${rupees(reopen)} or more and the app opens again (your cash will be below the ₹${rupees(status.cashLimit ?: 0.0)} limit).",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

/**
 * How the COD limit works when the server adjusts cash from earnings: limit = the bigger of the
 * city's starting limit (₹300) and the unpaid earnings. Null on an older server.
 */
fun codLimitRule(status: CashStatus): String? {
    if (!status.autoAdjust) return null
    val start = status.codStartLimit ?: return null
    return "Your COD limit is ₹${rupees(start)} or your unpaid earnings, whichever is more. " +
        "Cash you hold is cut from your earnings automatically, so earn more to carry more cash."
}

/** Dashboard notice while blocked but still finishing an accepted delivery. */
@Composable
fun CashLimitBanner(status: CashStatus) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cash_limit_banner"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Cash limit reached", fontWeight = FontWeight.Bold)
                Text(
                    "Finish your current delivery, then pay by UPI: any amount from ₹100, enough to bring your ₹${rupees(status.cashInHand)} " +
                        "below the limit. You will not get new orders until then.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun InfoCard(icon: @Composable () -> Unit, title: String, message: String) {
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            icon()
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, fontWeight = FontWeight.Bold)
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
