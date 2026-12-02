package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.DeliveryAssignment
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.TealContainer
import com.example.ui.theme.TealSecondary

/**
 * Pieces of the delivery screen of a multi-shop trip, kept as their own composables so the screen and the screenshot tests
 * show exactly the same thing.
 */

/** A picked-up shop's page while other shops of the trip are still to collect: no "Start ride", only "Go to next shop". */
@Composable
fun NextShopCard(shopsLeft: List<DeliveryAssignment>, onGo: (DeliveryAssignment) -> Unit) {
    if (shopsLeft.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth().testTag("pickup_next_shop_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = AmberContainer.copy(alpha = 0.25f))
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "This shop is collected ✓",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = EmeraldPrimary)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${shopsLeft.size} more shop(s) to collect before you go to the customer. Next: ${shopsLeft.first().storeName}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = { onGo(shopsLeft.first()) },
                // a long shop name may need two lines: the button grows instead of cutting the text
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("go_to_next_shop_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
            ) {
                Icon(Icons.Default.Storefront, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("GO TO NEXT SHOP: ${shopsLeft.first().storeName}", fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

/** "Customer pays online?" with the Show UPI QR button; for a trip it is ONE QR for all orders. */
@Composable
fun CollectOnlineCard(isTrip: Boolean, shopCount: Int, amount: Double, onShowQr: () -> Unit) {
    val amountText = if (amount % 1.0 == 0.0) amount.toLong().toString() else "%.2f".format(amount)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = TealContainer.copy(alpha = 0.3f))
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.QrCode2, contentDescription = null, tint = TealSecondary)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isTrip) "Customer online pay karega? (sab $shopCount orders, ek hi QR)" else "Customer online pay karega?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "UPI QR dikhao — paisa seedha Sndmart account me jaayega, aapke paas cash nahi aayega. Pay hote hi apne aap verify ho jaayega.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onShowQr,
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("collect_online_qr_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = TealSecondary)
            ) {
                Icon(Icons.Default.QrCode2, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Show UPI QR • ₹$amountText", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The customer can see the code in their app; this sends the SAME code once to their WhatsApp. */
@Composable
fun SendOtpWhatsAppButton(sending: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("send_otp_whatsapp_button"),
        shape = RoundedCornerShape(12.dp),
        enabled = !sending
    ) {
        if (sending) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = EmeraldPrimary, strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Sending OTP...", fontWeight = FontWeight.Bold)
        } else {
            Icon(Icons.Default.Send, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Send OTP to customer's WhatsApp", fontWeight = FontWeight.Bold)
        }
    }
}
