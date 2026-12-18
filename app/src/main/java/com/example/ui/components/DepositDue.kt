package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.EmeraldPrimary
import com.example.util.SlotFormat
import kotlinx.coroutines.delay

/**
 * Shown after the City Admin approves a new partner whose city asks for a security deposit.
 * The partner cannot go online or book slots until it is paid (or the admin marks it paid / waives it).
 */
@Composable
fun DepositDueScreen(
    amount: Double,
    isLoading: Boolean,
    onPay: () -> Unit,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit
) {
    // Picks up a payment confirmed later, or the admin marking it paid in cash.
    LaunchedEffect(Unit) { while (true) { delay(30_000L); onRefresh() } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding()
                .padding(24.dp).testTag("deposit_due_screen"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(20.dp))
            Box(Modifier.size(84.dp).clip(CircleShape).background(Color(0xFFD1FAE5)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.VerifiedUser, null, tint = EmeraldPrimary, modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text("You are approved!", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                "One last step: pay the security deposit to start taking orders.",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = Color(0xFF475569)
            )
            Spacer(Modifier.height(22.dp))
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFECFDF5))
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Security deposit", color = Color(0xFF047857), fontWeight = FontWeight.SemiBold)
                    Text("₹" + SlotFormat.rupees(amount), fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF064E3B))
                    Spacer(Modifier.height(12.dp))
                    Point("Paid once, by UPI.")
                    Point("Refundable: you get it back when you stop working with Sndmart, after your cash and orders are settled.")
                    Point("After paying you can go online and book delivery slots.")
                }
            }
            Spacer(Modifier.height(22.dp))
            Button(
                onClick = onPay,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().height(54.dp).testTag("pay_deposit_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
            ) {
                if (isLoading) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                else Text("Pay ₹${SlotFormat.rupees(amount)} by UPI", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Paid in cash at the hub? Ask your city admin to mark it paid, then tap Check status.",
                style = MaterialTheme.typography.labelMedium, color = Color(0xFF64748B), textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRefresh, enabled = !isLoading) { Text("Check status") }
                TextButton(onClick = onSignOut) { Text("Log out") }
            }
        }
    }
}

@Composable
private fun Point(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Filled.CheckCircle, null, tint = EmeraldPrimary, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF064E3B))
    }
}
