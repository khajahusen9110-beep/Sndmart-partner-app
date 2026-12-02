package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.CashStatus
import com.example.data.model.DeliveryAssignment
import com.example.data.model.OrderDbModel
import com.example.ui.components.CashSettlementPanel
import com.example.ui.components.CollectOnlineCard
import com.example.ui.components.NextShopCard
import com.example.ui.components.SendOtpWhatsAppButton
import com.example.ui.components.TripProgressCard
import com.example.ui.theme.MyApplicationTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the screens changed for multi-shop trips and cash handover, drawn with the real composables (nothing is mocked up).
 * They are written to app/build/previews/ so they can be looked at before an app is built.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class TripPreviewScreenshotTest {
    @get:Rule val composeTestRule = createComposeRule()

    private fun shop(id: String, name: String, lng: Double, status: String) = DeliveryAssignment(
        id = id, storeName = name, storeLat = 15.77, storeLng = lng, status = status, totalAmount = 100.0, paymentMode = "COD",
        orders = OrderDbModel(id = "o_$id", groupId = "G1", paymentMethod = "cash", totalAmount = 100.0)
    )

    private val one = listOf(shop("A", "Venkis Vegetables", 76.70, "accepted"), shop("B", "HKGN Fruits", 76.72, "accepted"), shop("C", "Suraj Sweet Mart", 76.74, "accepted"))
    private val two = listOf(shop("A", "Venkis Vegetables", 76.70, "picked_up"), shop("B", "HKGN Fruits", 76.72, "accepted"), shop("C", "Suraj Sweet Mart", 76.74, "accepted"))
    private val all = listOf(shop("A", "Venkis Vegetables", 76.70, "picked_up"), shop("B", "HKGN Fruits", 76.72, "picked_up"), shop("C", "Suraj Sweet Mart", 76.74, "picked_up"))

    @Composable private fun Frame(content: @Composable ColumnScope.() -> Unit) {
        MyApplicationTheme(darkTheme = false) {
            Surface(color = Color(0xFFF1F5F9)) {
                Column(Modifier.width(390.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }

    @Composable private fun Caption(text: String) =
        Text(text, fontWeight = FontWeight.Bold, color = Color(0xFF475569), style = MaterialTheme.typography.labelLarge)

    private fun snap(name: String) {
        composeTestRule.onRoot().captureRoboImage(filePath = "build/previews/$name.png")
    }

    @Test fun one_shop_at_a_time() {
        composeTestRule.setContent {
            Frame {
                Caption("1) Rider is at the FIRST shop (this shop's own page opens)")
                TripProgressCard(current = one[0], all = one, partnerLat = 15.77, partnerLng = 76.69)
                Caption("2) After pickup + photo the NEXT shop's page opens by itself")
                TripProgressCard(current = two[1], all = two, partnerLat = 15.77, partnerLng = 76.70)
            }
        }
        snap("1a_one_shop_at_a_time")
    }

    // Kept on its own picture: stacked under the others it is taller than the screen and the last button gets squeezed.
    @Test fun a_collected_shop_page_offers_the_next_shop() {
        composeTestRule.setContent {
            Frame {
                Caption("3) A collected shop's page: no 'Start ride' while shops are left")
                TripProgressCard(current = two[0], all = two, partnerLat = 15.77, partnerLng = 76.70)
                NextShopCard(shopsLeft = listOf(two[1], two[2])) {}
            }
        }
        snap("1b_next_shop_button")
    }

    @Test fun after_all_pickups_one_qr_and_send_otp() {
        composeTestRule.setContent {
            Frame {
                Caption("All three shops collected")
                TripProgressCard(current = all[2], all = all, partnerLat = 15.77, partnerLng = 76.74)
                Caption("ONE UPI QR for the whole trip (₹236 = 192 + 44 ...)")
                CollectOnlineCard(isTrip = true, shopCount = 3, amount = 236.0) {}
                Caption("Step 4: OTP at the customer's door")
                SendOtpWhatsAppButton(sending = false) {}
                SendOtpWhatsAppButton(sending = true) {}
            }
        }
        snap("2_one_qr_and_send_otp")
    }

    private fun cash(inHand: Double, upi: String?) = CashStatus(cashInHand = inHand, cashLimit = 2000.0, blocked = inHand >= 2000.0, settlementUpiId = upi, settlementUpiName = "Sndmart")

    @Test fun cash_handover_blocked_2100_of_2000() {
        composeTestRule.setContent {
            Frame {
                Caption("Blocked: holds ₹2,100, limit ₹2,000 (pay online)")
                CashSettlementPanel(status = cash(2100.0, null), isLoading = false, onSubmit = { _, _, _ -> }, onPayOnline = {})
            }
        }
        snap("3_cash_blocked_2100")
    }

    @Test fun cash_handover_voluntary_1500_of_2000() {
        composeTestRule.setContent {
            Frame {
                Caption("Not blocked: holds ₹1,500, limit ₹2,000 (can still pay any amount from ₹100)")
                CashSettlementPanel(status = cash(1500.0, null), isLoading = false, onSubmit = { _, _, _ -> }, onPayOnline = {})
            }
        }
        snap("4_cash_voluntary_1500")
    }
}
