package com.example.data.model

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class City(
    val id: String,
    val name: String
)

@JsonClass(generateAdapter = true)
data class DeliveryPartner(
    val id: String,
    @Json(name = "user_id") val userId: String = "",
    val name: String = "",
    // can be empty in the database: a required value here would make the whole profile unreadable
    val phone: String? = null,
    val email: String? = null,
    @Json(name = "city_id") val cityId: String? = null,
    @Json(name = "vehicle_type") val vehicleType: String = "Bike",
    @Json(name = "vehicle_number") val vehicleNumber: String = "",
    @Json(name = "aadhar_document_url") val aadharDocumentUrl: String? = null,
    @Json(name = "driving_licence_url") val drivingLicenceUrl: String? = null,
    @Json(name = "approval_status") val approvalStatus: String = "pending", // "pending", "approved", "rejected"
    @Json(name = "rejection_reason") val rejectionReason: String? = null,
    @Json(name = "is_online") val isOnline: Boolean = false,
    @Json(name = "is_available") val isAvailable: Boolean = true,
    @Json(name = "is_verified") val isVerified: Boolean = false,
    @Json(name = "is_active") val isActive: Boolean = true,
    @Json(name = "total_deliveries") val totalDeliveries: Int = 0,
    @Json(name = "avg_rating") val avgRating: Double = 5.0,
    @Json(name = "total_ratings") val totalRatings: Int = 0,
    @Json(name = "latitude") val latitude: Double? = null,
    @Json(name = "longitude") val longitude: Double? = null,
    @Json(name = "last_location_at") val lastLocationAt: String? = null,
    @Json(name = "current_lat") val currentLat: Double? = null,
    @Json(name = "current_lng") val currentLng: Double? = null,
    @Json(name = "payout_method") val payoutMethod: String? = null,
    @Json(name = "account_holder_name") val accountHolderName: String? = null,
    @Json(name = "account_number") val accountNumber: String? = null,
    @Json(name = "ifsc_code") val ifscCode: String? = null,
    @Json(name = "bank_name") val bankName: String? = null,
    @Json(name = "upi_id") val upiId: String? = null,
    @Json(name = "bank_details_verified") val bankDetailsVerified: Boolean = false,
    @Json(name = "created_at") val createdAt: String? = null
)

@JsonClass(generateAdapter = true)
data class DeliveryAssignmentDetails(
    @Json(name = "assignment_id") val assignmentId: String,
    @Json(name = "assignment_status") val assignmentStatus: String = "assigned",
    @Json(name = "expires_at") val expiresAt: String? = null,
    @Json(name = "order_number") val orderNumber: String = "",
    @Json(name = "total_amount") val totalAmount: Double = 0.0,
    @Json(name = "delivery_fee") val deliveryFee: Double = 0.0,
    @Json(name = "payment_method") val paymentMethod: String = "cash",
    val customer: CustomerInfo? = null,
    @Json(name = "drop_address") val dropAddress: DropAddressInfo? = null,
    val pickup: PickupInfo? = null,
    val items: List<OrderItemInfo> = emptyList(),
    @Json(name = "delivery_otp") val deliveryOtp: String? = null
)

@JsonClass(generateAdapter = true)
data class CustomerInfo(
    val name: String = "",
    val phone: String = ""
)

@JsonClass(generateAdapter = true)
data class DropAddressInfo(
    @Json(name = "address_line") val addressLine: String = "",
    val landmark: String? = null,
    @Json(name = "maps_link") val mapsLink: String? = null
)

@JsonClass(generateAdapter = true)
data class PickupInfo(
    val type: String = "vendor", // vendor or warehouse
    val name: String = "",
    val phone: String = "",
    @Json(name = "maps_link") val mapsLink: String? = null
)

@JsonClass(generateAdapter = true)
data class OrderItem(
    val id: String? = null,
    @Json(name = "order_id") val orderId: String? = null,
    @Json(name = "product_name") val productName: String = "",
    @Json(name = "variant_label") val variantLabel: String? = null,
    val quantity: Int = 1,
    @Json(name = "unit_price") val unitPrice: Double = 0.0,
    @Json(name = "total_price") val totalPrice: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class OrderItemInfo(
    @Json(name = "product_name") val productName: String = "",
    val variant: String? = null,
    val quantity: Int = 1,
    @Json(name = "unit_price") val unitPrice: Double = 0.0,
    @Json(name = "total_price") val totalPrice: Double = 0.0,
    @Json(name = "image_url") val imageUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class DeliveryAssignment(
    val id: String,
    @Json(name = "order_id") val orderId: String = "",
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String? = null,
    val status: String = "assigned", // assigned, accepted, arrived_pickup, picked_up, out_for_delivery, arrived_drop, delivered, rejected, cancelled
    val orderNumber: String = "",
    val storeName: String = "Sndmart Hub",
    val storeAddress: String = "",
    val storePhone: String = "",
    val storeLat: Double = 15.8061517,
    val storeLng: Double = 76.7650682,
    val customerName: String = "",
    val customerAddress: String = "",
    val customerPhone: String = "",
    val customerLat: Double = 15.8080,
    val customerLng: Double = 76.7680,
    /** true when customerLat/Lng is the customer's phone location from order time (not the saved address pin) */
    val customerLocationLive: Boolean = false,
    val itemsSummary: String = "",
    val itemCount: Int = 1,
    val totalAmount: Double = 0.0,
    val paymentMode: String = "PREPAID", // COD or PREPAID
    val paymentStatus: String = "", // orders.payment_status: paid, pending, cod
    val deliveryFee: Double = 45.0,
    val estimatedPickupDistanceKm: Double = 1.2,
    val estimatedDropDistanceKm: Double = 3.5,
    @Json(name = "pickup_photo_url") val pickupPhotoUrl: String? = null,
    @Json(name = "delivered_photo_url") val deliveredPhotoUrl: String? = null,
    @Json(name = "assigned_at") val assignedAt: String? = null,
    @Json(name = "accepted_at") val acceptedAt: String? = null,
    @Json(name = "picked_up_at") val pickedUpAt: String? = null,
    @Json(name = "delivered_at") val deliveredAt: String? = null,
    @Json(name = "expires_at") val expiresAt: String? = null,
    @Json(name = "estimated_delivery_minutes") val estimatedDeliveryMinutes: Int? = null,
    @Json(name = "estimated_delivery_at") val estimatedDeliveryAt: String? = null,
    @Json(name = "delivery_otp") val deliveryOtp: String? = null,
    @Json(name = "created_at") val createdAt: String = "",
    val expiresInSeconds: Int = 60,
    val details: DeliveryAssignmentDetails? = null,
    val orders: OrderDbModel? = null,
    val orderItems: List<OrderItem> = emptyList()
) {
    /** The order came from the hotel's own website (shown as a "Website order" label; the trip itself is the same). */
    val isWebsiteOrder: Boolean get() = orders?.channel == "website"
}

@JsonClass(generateAdapter = true)
data class OrderDbModel(
    val id: String,
    @Json(name = "order_number") val orderNumber: String? = null,
    @Json(name = "vendor_id") val vendorId: String? = null,
    @Json(name = "address_id") val addressId: String? = null,
    @Json(name = "city_id") val cityId: String? = null,
    /** Set when the customer ordered from several shops at once: all those orders go to one rider */
    @Json(name = "group_id") val groupId: String? = null,
    @Json(name = "total_amount") val totalAmount: Double? = null,
    @Json(name = "delivery_fee") val deliveryFee: Double? = null,
    @Json(name = "payment_method") val paymentMethod: String? = null,
    @Json(name = "payment_status") val paymentStatus: String? = null,
    /** Cash on Delivery with an advance paid online: the rider collects only cod_amount, not the full total */
    @Json(name = "advance_state") val advanceState: String? = null,
    @Json(name = "cod_amount") val codAmount: Double? = null,
    @Json(name = "delivery_instructions") val deliveryInstructions: String? = null,
    @Json(name = "delivery_type") val deliveryType: String? = null,
    @Json(name = "scheduled_for") val scheduledFor: String? = null,
    @Json(name = "scheduled_until") val scheduledUntil: String? = null,
    @Json(name = "prepare_from") val prepareFrom: String? = null,
    /** "app" or "website" (the hotel's own website; Sndmart riders deliver those too) */
    val channel: String? = null,
    val vendors: VendorDbModel? = null,
    @Json(name = "customer_addresses") val customerAddresses: CustomerAddressDbModel? = null,
    val cities: CityDbModel? = null,
    @Json(name = "order_items") val orderItems: List<OrderItem>? = null
)

@JsonClass(generateAdapter = true)
data class VendorDbModel(
    val id: String,
    val name: String? = null,
    @Json(name = "vendor_type") val vendorType: String? = null,
    @Json(name = "store_category_id") val storeCategoryId: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val address: String? = null,
    val phone: String? = null
)

/** The customer's real position when the order was placed (phone GPS), with its accuracy and the distance from the saved address pin. */
@JsonClass(generateAdapter = true)
data class OrderLiveLocation(
    @Json(name = "order_id") val orderId: String? = null,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    @Json(name = "accuracy_m") val accuracyM: Double? = null,
    @Json(name = "distance_from_address_m") val distanceFromAddressM: Double? = null
)

@JsonClass(generateAdapter = true)
data class CustomerAddressDbModel(
    val id: String,
    @Json(name = "user_id") val userId: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    @Json(name = "recipient_name") val recipientName: String? = null,
    val phone: String? = null,
    @Json(name = "address_line") val addressLine: String? = null,
    val landmark: String? = null,
    val city: String? = null,
    val pincode: String? = null
)

/** What the partner earns for the trip of one order (base + extra pickups + km); lead=false means the pay sits on the first order of the trip */
@JsonClass(generateAdapter = true)
data class PartnerTripPay(
    @Json(name = "order_id") val orderId: String = "",
    val total: Double = 0.0,
    val lead: Boolean = true,
    @Json(name = "km_pay") val kmPay: Double = 0.0,
    @Json(name = "pickup_pay") val pickupPay: Double = 0.0,
    @Json(name = "distance_km") val distanceKm: Double = 0.0,
    val pickups: Int = 1
)

/** One drop address of the partner's own orders, from partner_order_addresses (never carries the customer's phone) */
@JsonClass(generateAdapter = true)
data class PartnerOrderAddress(
    @Json(name = "order_id") val orderId: String,
    val id: String? = null,
    @Json(name = "user_id") val userId: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    @Json(name = "recipient_name") val recipientName: String? = null,
    @Json(name = "address_line") val addressLine: String? = null,
    val landmark: String? = null,
    val city: String? = null,
    val pincode: String? = null
)

@JsonClass(generateAdapter = true)
data class CityDbModel(
    val id: String,
    val name: String? = null,
    @Json(name = "center_lat") val centerLat: Double? = null,
    @Json(name = "center_lng") val centerLng: Double? = null
)

@JsonClass(generateAdapter = true)
data class DeliveryEarning(
    val id: String,
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String = "",
    // a Quick Helper job has no delivery order: order_id is empty and source is "helper"
    @Json(name = "order_id") val orderId: String? = null,
    @Json(name = "order_number") val orderNumber: String = "",
    val source: String = "delivery",
    @Json(name = "delivery_fee") val deliveryFee: Double = 0.0,
    val incentive: Double = 0.0,
    val penalty: Double = 0.0,
    @Json(name = "net_earning") val netEarning: Double = 0.0,
    // breakdown of the delivery pay: base + extra pickups + km beyond the base distance
    @Json(name = "km_pay") val kmPay: Double = 0.0,
    @Json(name = "pickup_pay") val pickupPay: Double = 0.0,
    @Json(name = "distance_km") val distanceKm: Double? = null,
    @Json(name = "pickup_count") val pickupCount: Int = 1,
    val status: String = "approved", // pending, approved, paid
    @Json(name = "paid_at") val paidAt: String? = null,
    @Json(name = "created_at") val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class CashLedgerOrderModel(
    @Json(name = "order_number") val orderNumber: String? = null
)

@JsonClass(generateAdapter = true)
data class CashLedgerEntry(
    val id: String,
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String = "",
    @Json(name = "entry_type") val entryType: String, // "collected", "remitted"
    val amount: Double,
    @Json(name = "order_id") val orderId: String? = null,
    @Json(name = "order_number") val orderNumber: String? = null,
    val note: String? = null,
    val notes: String? = null,
    val status: String = "confirmed", // "confirmed" | "pending" | "rejected" (remittances start pending)
    @Json(name = "confirmed_at") val confirmedAt: String? = null,
    @Json(name = "created_at") val createdAt: String = "",
    val orders: CashLedgerOrderModel? = null
)

/** Latest cash settlement (UPI payment of cash in hand) the partner submitted. */
@JsonClass(generateAdapter = true)
data class CashSettlementInfo(
    val id: String? = null,
    val amount: Double = 0.0,
    val status: String = "", // "pending" | "confirmed" | "rejected"
    val utr: String? = null,
    val note: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "confirmed_at") val confirmedAt: String? = null
)

/**
 * Server view of the partner's COD cash (rpc delivery_partner_get_cash_status). Cash in hand
 * counts only settlements the city admin has verified; at [cashLimit] the partner is blocked.
 */
@JsonClass(generateAdapter = true)
data class CashStatus(
    @Json(name = "cash_in_hand") val cashInHand: Double = 0.0,
    @Json(name = "pending_settlement") val pendingSettlement: Double = 0.0,
    @Json(name = "cash_limit") val cashLimit: Double? = null,
    val blocked: Boolean = false,
    @Json(name = "has_active_delivery") val hasActiveDelivery: Boolean = false,
    @Json(name = "settlement_upi_id") val settlementUpiId: String? = null,
    @Json(name = "settlement_upi_name") val settlementUpiName: String? = null,
    @Json(name = "earning_per_order") val earningPerOrder: Double? = null,
    @Json(name = "last_settlement") val lastSettlement: CashSettlementInfo? = null,
    /** The city's starting COD limit (₹300 by default); the real limit is the bigger of this and [wallet]. */
    @Json(name = "cod_start_limit") val codStartLimit: Double? = null,
    /** Unpaid earnings: COD cash is cut from them automatically. */
    val wallet: Double? = null,
    @Json(name = "auto_adjust") val autoAdjust: Boolean = false
) {
    /** The app is locked on the settlement screen (deliveries already accepted come first). */
    val mustSettle: Boolean get() = blocked && !hasActiveDelivery

    /** A settlement was submitted and waits for the city admin. */
    val awaitingVerification: Boolean get() = pendingSettlement > 0.0
}

/** Response of the partner-cash-payment edge function (create / verify / sync). */
@JsonClass(generateAdapter = true)
data class CashPayOrder(
    @Json(name = "razorpay_order_id") val razorpayOrderId: String? = null,
    val amount: Long = 0,
    val currency: String? = null,
    @Json(name = "key_id") val keyId: String? = null,
    @Json(name = "payment_id") val paymentId: String? = null,
    val success: Boolean = false,
    val result: String? = null,
    val error: String? = null
)

/**
 * Response of the partner-order-qr edge function: a door-step UPI QR for collecting a
 * cash-on-delivery order online (money goes to the Sndmart account, not the partner).
 * [action "check"] returns only paymentStatus/changed.
 */
@JsonClass(generateAdapter = true)
data class OrderQrResponse(
    @Json(name = "qr_id") val qrId: String? = null,
    @Json(name = "image_url") val imageUrl: String? = null,
    val amount: Long = 0,
    @Json(name = "order_number") val orderNumber: String? = null,
    @Json(name = "payment_status") val paymentStatus: String? = null,
    val changed: Boolean = false,
    /** For the ONE QR of a multi-shop trip: how many orders it covers */
    @Json(name = "group_orders") val groupOrders: Int = 0,
    val error: String? = null
) {
    val isPaid: Boolean get() = paymentStatus.equals("paid", ignoreCase = true)
}

/** Answer of "Send OTP to the customer's WhatsApp" (delivery_partner_send_delivery_otp). */
data class OtpSendResult(val ok: Boolean, val channel: String? = null, val reason: String? = null, val seconds: Int = 0)

@JsonClass(generateAdapter = true)
data class DeliveryPartnerBankDetails(
    val id: String? = null,
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String = "",
    @Json(name = "payout_method") val payoutMethod: String = "bank",
    @Json(name = "account_holder_name") val accountHolderName: String? = null,
    @Json(name = "account_number") val accountNumber: String? = null,
    @Json(name = "ifsc_code") val ifscCode: String? = null,
    @Json(name = "bank_name") val bankName: String? = null,
    @Json(name = "upi_id") val upiId: String? = null,
    @Json(name = "is_verified") val isVerified: Boolean = false,
    @Json(name = "created_at") val createdAt: String? = null
)

@JsonClass(generateAdapter = true)
data class PaymentRequest(
    val id: String,
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String = "",
    val amount: Double,
    val status: String = "pending", // pending, processed, rejected
    val note: String? = null,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "updated_at") val updatedAt: String? = null,
    @Json(name = "paid_at") val paidAt: String? = null,
    @Json(name = "payout_method") val payoutMethod: String = "bank",
    @Json(name = "account_summary") val accountSummary: String = "",
    @Json(name = "requested_at") val requestedAt: String = "",
    @Json(name = "processed_at") val processedAt: String? = null
)

@JsonClass(generateAdapter = true)
data class ProfileCustomer(
    @Json(name = "full_name") val fullName: String? = null
)

@JsonClass(generateAdapter = true)
data class DeliveryPartnerReview(
    val id: String,
    @Json(name = "delivery_partner_id") val deliveryPartnerId: String = "",
    @Json(name = "customer_id") val customerId: String? = null,
    @Json(name = "order_id") val orderId: String? = null,
    val rating: Double = 5.0,
    val comment: String? = null,
    val review: String? = null,
    @Json(name = "customer_name") val customerName: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    val profiles: ProfileCustomer? = null
) {
    val reviewerName: String
        get() = profiles?.fullName ?: customerName ?: "Verified Customer"
}

@JsonClass(generateAdapter = true)
data class InAppNotification(
    val id: String,
    @Json(name = "user_id") val userId: String = "",
    val title: String = "",
    val body: String? = null,
    val message: String = "",
    val type: String = "info",
    @Json(name = "is_read") val isRead: Boolean = false,
    @Json(name = "created_at") val createdAt: String = ""
)

// Request payloads for RPC and Auth
data class PhoneOtpRequest(
    val phone: String
)

data class VerifyOtpRequest(
    val phone: String,
    val token: String,
    val type: String = "sms"
)

data class SetOnlineRpcParams(
    val p_online: Boolean
)

data class UpdateLocationRpcParams(
    val p_lat: Double,
    val p_lng: Double
)

data class RespondAssignmentRpcParams(
    val p_assignment_id: String,
    val p_accept: Boolean
)

data class GetAssignmentDetailsRpcParams(
    val p_assignment_id: String
)

data class PickupRpcParams(
    val p_assignment_id: String,
    val p_pickup_photo_url: String
)

data class DeliverRpcParams(
    val p_assignment_id: String,
    val p_otp: String,
    val p_delivered_photo_url: String
)

data class UpsertBankDetailsRpcParams(
    val p_payout_method: String,
    val p_account_holder_name: String,
    val p_account_number: String,
    val p_ifsc_code: String,
    val p_bank_name: String,
    val p_upi_id: String? = null
)

data class RequestPaymentRpcParams(
    val p_amount: Double
)

data class RequestCashRemittanceRpcParams(
    val p_amount: Double,
    val p_note: String? = null
)

data class GetCashBalanceRpcParams(
    val p_delivery_partner_id: String
)

@JsonClass(generateAdapter = true)
data class AppVersionInfo(
    val platform: String = "delivery_partner_app",
    @Json(name = "minimum_supported_version") val minimumSupportedVersion: String? = null,
    @Json(name = "latest_version") val latestVersion: String? = null,
    @Json(name = "force_update") val forceUpdate: Boolean = false,
    @Json(name = "update_message") val updateMessage: String? = null,
    @Json(name = "download_url") val downloadUrl: String? = null
)

data class MaintenanceModeSetting(
    val enabled: Boolean = false,
    val message: String? = null
)

sealed class UploadState {
    object Idle : UploadState()
    object Uploading : UploadState()
    data class Success(val path: String) : UploadState()
    data class Error(val message: String) : UploadState()
}

// ---------- Quick Helper: a short booking (30 / 60 / 90 minutes) for a customer's task ----------

@JsonClass(generateAdapter = true)
data class HelperExtensionAsk(
    val id: String,
    val minutes: Int = 0,
    val amount: Double = 0.0,
    @Json(name = "expires_at") val expiresAt: String? = null
)

@JsonClass(generateAdapter = true)
data class HelperJob(
    val id: String,
    @Json(name = "booking_number") val bookingNumber: String = "",
    val status: String = "requested", // requested, accepted, on_the_way, started, completed, cancelled, expired
    @Json(name = "task_type") val taskType: String = "",
    @Json(name = "task_description") val taskDescription: String = "",
    @Json(name = "photo_paths") val photoPaths: List<String> = emptyList(),
    @Json(name = "duration_minutes") val durationMinutes: Int = 30,
    @Json(name = "requested_for") val requestedFor: String? = null,
    @Json(name = "address_line") val addressLine: String = "",
    val landmark: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    /** The customer's real GPS position when booking (with accuracy and distance from the saved address pin). */
    @Json(name = "live_lat") val liveLat: Double? = null,
    @Json(name = "live_lng") val liveLng: Double? = null,
    @Json(name = "live_accuracy_m") val liveAccuracyM: Double? = null,
    @Json(name = "live_distance_m") val liveDistanceM: Double? = null,
    @Json(name = "customer_name") val customerName: String? = null,
    @Json(name = "contact_phone") val contactPhone: String? = null,
    @Json(name = "price_total") val priceTotal: Double = 0.0,
    @Json(name = "helper_amount") val helperAmount: Double = 0.0,
    @Json(name = "payment_method") val paymentMethod: String = "cash",
    @Json(name = "payment_status") val paymentStatus: String = "unpaid",
    @Json(name = "payment_collected") val paymentCollected: Boolean = false,
    @Json(name = "started_at") val startedAt: String? = null,
    @Json(name = "ends_at") val endsAt: String? = null,
    @Json(name = "expires_at") val expiresAt: String? = null,
    @Json(name = "created_at") val createdAt: String? = null,
    @Json(name = "pending_extension") val pendingExtension: HelperExtensionAsk? = null
)

/** One kind of work (a City Admin helper category) this partner can tick as "I do this". */
data class HelperTag(val id: String, val name: String, val selected: Boolean)

@JsonClass(generateAdapter = true)
data class HelperStatusDto(
    val enabled: Boolean = false,
    @Json(name = "has_bookings") val hasBookings: Boolean = false,
    @Json(name = "avg_rating") val avgRating: Double? = null,
    @Json(name = "total_ratings") val totalRatings: Int = 0
)

@JsonClass(generateAdapter = true)
data class HelperSummaryDto(
    @Json(name = "today_jobs") val todayJobs: Int = 0,
    @Json(name = "today_earned") val todayEarned: Double = 0.0,
    @Json(name = "total_jobs") val totalJobs: Int = 0,
    @Json(name = "total_earned") val totalEarned: Double = 0.0,
    @Json(name = "to_receive") val toReceive: Double = 0.0,
    @Json(name = "to_pay") val toPay: Double = 0.0
)


/** Partner incentives for today (read by hand from the server's JSON). */
/**
 * One target. Targets add up: [amount] is this target's own extra (5 orders = ₹50, 8 = ₹80, 12 = ₹120),
 * [bonus] is the running total up to it (₹50, ₹130, ₹250).
 */
data class IncentiveSlab(val minDeliveries: Int, val bonus: Double, val reached: Boolean, val amount: Double = bonus)

/** The server sends "bonus" (running total) and "amount" (own extra); an older server sends only the total. */
internal fun incentiveSlabs(a: org.json.JSONArray?): List<IncentiveSlab> {
    if (a == null) return emptyList()
    var prev = 0.0
    return (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        val total = o.optDouble("bonus", 0.0)
        val own = if (o.has("amount") && !o.isNull("amount")) o.optDouble("amount", 0.0) else (total - prev).coerceAtLeast(0.0)
        prev = total
        IncentiveSlab(o.optInt("min_deliveries"), total, o.optBoolean("reached"), own)
    }
}
data class IncentivePeak(val name: String, val extra: Double, val startsAt: String?, val endsAt: String?)
data class IncentiveDay(val day: String, val deliveries: Int, val incentive: Double)
data class WeeklyDay(val day: String, val deliveries: Int)
data class WeeklyHistory(val weekStart: String, val deliveries: Int, val earned: Double)
/** Weekly targets (Monday 12:00 AM to Sunday, India time); the bonus is credited by the server when a target is reached. */
data class WeeklyIncentive(
    val weekStart: String,
    val deliveries: Int,
    val activeDays: Int,
    val minActiveDays: Int,
    val slabs: List<IncentiveSlab>,
    val days: List<WeeklyDay>,
    val history: List<WeeklyHistory>,
    val earnedWeek: Double,
    val acceptancePct: Int,
    val minAcceptancePct: Int,
    val acceptanceOk: Boolean
)
data class IncentiveStatus(
    val enabled: Boolean,
    val dailyEnabled: Boolean = true,
    val weekly: WeeklyIncentive? = null,
    val todayDeliveries: Int = 0,
    val slabs: List<IncentiveSlab> = emptyList(),
    val earnedToday: Double = 0.0,
    val peakToday: Double = 0.0,
    val dailyToday: Double = 0.0,
    val currentPeak: IncentivePeak? = null,
    val nextPeak: IncentivePeak? = null,
    val week: List<IncentiveDay> = emptyList(),
    val acceptancePct: Int = 100,
    val acceptanceOffers: Int = 0,
    val minAcceptancePct: Int = 0,
    val minOffers: Int = 0,
    val acceptanceOk: Boolean = true
) {
    companion object {
        fun from(o: org.json.JSONObject): IncentiveStatus {
            if (!o.optBoolean("enabled", false)) return IncentiveStatus(false)
            fun peak(p: org.json.JSONObject?) = p?.let { IncentivePeak(it.optString("name"), it.optDouble("extra", 0.0), if (it.isNull("starts_at")) null else it.optString("starts_at"), if (it.isNull("ends_at")) null else it.optString("ends_at")) }
            val sl = o.optJSONArray("slabs")
            val wk = o.optJSONArray("week")
            val acc = o.optJSONObject("acceptance")
            val wkInc = o.optJSONObject("weekly")?.let { w ->
                val da = w.optJSONArray("days"); val ha = w.optJSONArray("history"); val wa = w.optJSONObject("acceptance")
                WeeklyIncentive(
                    weekStart = w.optString("week_start"), deliveries = w.optInt("deliveries"), activeDays = w.optInt("active_days"), minActiveDays = w.optInt("min_active_days"),
                    slabs = incentiveSlabs(w.optJSONArray("slabs")),
                    days = if (da == null) emptyList() else (0 until da.length()).map { i -> da.getJSONObject(i).let { WeeklyDay(it.optString("day"), it.optInt("deliveries")) } },
                    history = if (ha == null) emptyList() else (0 until ha.length()).map { i -> ha.getJSONObject(i).let { WeeklyHistory(it.optString("week_start"), it.optInt("deliveries"), it.optDouble("earned", 0.0)) } },
                    earnedWeek = w.optDouble("earned_week", 0.0), acceptancePct = wa?.optInt("pct", 100) ?: 100,
                    minAcceptancePct = wa?.optInt("min_pct", 0) ?: 0, acceptanceOk = wa?.optBoolean("ok", true) ?: true
                )
            }
            return IncentiveStatus(
                enabled = true, dailyEnabled = o.optBoolean("daily_enabled", true), weekly = wkInc,
                todayDeliveries = o.optInt("today_deliveries"),
                slabs = incentiveSlabs(sl),
                earnedToday = o.optDouble("earned_today", 0.0), peakToday = o.optDouble("peak_today", 0.0), dailyToday = o.optDouble("daily_today", 0.0),
                currentPeak = peak(o.optJSONObject("current_peak")), nextPeak = peak(o.optJSONObject("next_peak")),
                week = if (wk == null) emptyList() else (0 until wk.length()).map { i -> wk.getJSONObject(i).let { IncentiveDay(it.optString("day"), it.optInt("deliveries"), it.optDouble("incentive", 0.0)) } },
                acceptancePct = acc?.optInt("pct", 100) ?: 100, acceptanceOffers = acc?.optInt("offers", 0) ?: 0,
                minAcceptancePct = acc?.optInt("min_pct", 0) ?: 0, minOffers = acc?.optInt("min_offers", 0) ?: 0, acceptanceOk = acc?.optBoolean("ok", true) ?: true
            )
        }
    }
}
