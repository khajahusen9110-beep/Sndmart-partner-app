package com.example.data.remote

import android.app.NotificationManager
import android.content.Context
import android.location.Location
import android.util.Log
import com.example.BuildConfig
import com.example.data.local.AppPreferences
import com.example.data.model.*
import com.example.service.OrderAlert
import com.example.service.OrderAlertNotifier
import com.example.util.ServerClock
import com.example.util.parseIsoMillis
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class SupabaseRepository(
    private val context: Context,
    private val prefs: AppPreferences
) {
    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    private val refreshMutex = Mutex()

    private val _dataFetchError = MutableStateFlow<String?>(null)
    val dataFetchError: StateFlow<String?> = _dataFetchError.asStateFlow()

    private val _isDataLoading = MutableStateFlow(false)
    val isDataLoading: StateFlow<Boolean> = _isDataLoading.asStateFlow()

    var onSessionExpired: ((String) -> Unit)? = null

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // The default allows only 5 requests at a time per host; the start-up asks for 8 things at once.
            .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 24 })
            .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .authenticator { _, response ->
                if (responseCount(response) >= 2) return@authenticator null
                val path = response.request.url.encodedPath
                if (path.contains("auth/v1/token") || path.contains("auth/v1/verify") || path.contains("auth/v1/signup")) {
                    return@authenticator null
                }

                val currentRefreshToken = prefs.refreshToken
                if (currentRefreshToken.isNullOrBlank()) {
                    coroutineScope.launch {
                        onSessionExpired?.invoke("Your session expired, please log in again")
                    }
                    return@authenticator null
                }

                val sentToken = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
                val refreshSuccess = runBlocking {
                    refreshOutcome(sentToken) == RefreshOutcome.OK
                }

                if (refreshSuccess) {
                    val newToken = prefs.token
                    if (!newToken.isNullOrEmpty()) {
                        return@authenticator response.request.newBuilder()
                            .header("Authorization", "Bearer $newToken")
                            .build()
                    }
                }
                null
            }
            // Learn the server clock from every response (see ServerClock).
            .addNetworkInterceptor { chain ->
                chain.proceed(chain.request()).also { ServerClock.onServerDate(it.header("Date")) }
            }
            .addInterceptor(HttpLoggingInterceptor().apply {
                // Bodies carry passwords, OTPs and tokens: only log them in debug builds.
                level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
                redactHeader("Authorization")
                redactHeader("apikey")
            })
            .build()
    }

    private fun responseCount(response: okhttp3.Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    private val apiService: SupabaseApiService = createApiService(prefs.customSupabaseUrl)

    /** Bearer for user-scoped calls. Never falls back to the anon key: that would silently run as anonymous. */
    private fun bearer(): String {
        val token = prefs.token
        if (token.isNullOrBlank()) throw IllegalStateException("You are signed out. Please log in again.")
        return "Bearer $token"
    }

    /** Bearer for public reads (app_versions, app_settings, cities) that also work before login. */
    private fun bearerOrAnon(): String = "Bearer ${prefs.token ?: prefs.customSupabaseKey}"

    /** Human readable message from a PostgREST / GoTrue error body. */
    private fun errorMessage(response: retrofit2.Response<*>, fallback: String): String {
        val raw = try { response.errorBody()?.string().orEmpty() } catch (e: Exception) { "" }
        if (response.code() == 404 && raw.contains("PGRST202")) {
            return "This feature is not available on the server yet. Please contact your hub."
        }
        return try {
            val obj = JSONObject(raw)
            listOf("message", "msg", "error_description", "error")
                .map { obj.optString(it, "") }
                .firstOrNull { it.isNotBlank() && it != "null" }
                ?: "$fallback (HTTP ${response.code()})"
        } catch (e: Exception) {
            if (raw.isNotBlank() && raw.length < 200) raw else "$fallback (HTTP ${response.code()})"
        }
    }

    // In-memory state
    private val _currentPartner = MutableStateFlow<DeliveryPartner?>(null)
    val currentPartner: StateFlow<DeliveryPartner?> = _currentPartner.asStateFlow()

    private val _assignments = MutableStateFlow<List<DeliveryAssignment>>(emptyList())
    val assignments: StateFlow<List<DeliveryAssignment>> = _assignments.asStateFlow()

    private var assignmentsPage = 0
    val ASSIGNMENTS_PAGE_SIZE = 20
    private val _canLoadMoreAssignments = MutableStateFlow(true)
    val canLoadMoreAssignments: StateFlow<Boolean> = _canLoadMoreAssignments.asStateFlow()
    private val _isLoadingMoreAssignments = MutableStateFlow(false)
    val isLoadingMoreAssignments: StateFlow<Boolean> = _isLoadingMoreAssignments.asStateFlow()

    private var cachedCities: List<City>? = null

    private val _incomingAssignmentAlert = MutableStateFlow<DeliveryAssignment?>(null)
    val incomingAssignmentAlert: StateFlow<DeliveryAssignment?> = _incomingAssignmentAlert.asStateFlow()

    fun setIncomingAssignmentAlert(assignment: DeliveryAssignment) {
        if (!isAssignmentHandled(assignment.id) && !isAssignmentExpired(assignment)) {
            _incomingAssignmentAlert.value = assignment
        }
    }

    private val handledAssignmentIds = Collections.synchronizedSet(prefs.getHandledAssignmentIds().toMutableSet())

    fun isAssignmentHandled(id: String): Boolean = handledAssignmentIds.contains(id)

    fun markAssignmentHandled(id: String) {
        if (id.isNotBlank()) {
            handledAssignmentIds.add(id)
            prefs.addHandledAssignmentId(id)
        }
    }

    fun dismissIncomingAlert(assignmentId: String) {
        if (assignmentId.isNotBlank()) {
            markAssignmentHandled(assignmentId)
        }
        if (_incomingAssignmentAlert.value?.id == assignmentId) {
            _incomingAssignmentAlert.value = null
        }
        cancelIncomingNotification(assignmentId)
    }

    /** Stops the ringing order alert (and closes its full-screen screen) for this offer. */
    fun cancelIncomingNotification(assignmentId: String) {
        try {
            OrderAlertNotifier.cancel(context, assignmentId)
        } catch (e: Exception) {
            Log.w("SupabaseRepo", "Notification cancel error: ${e.message}")
        }
    }

    /**
     * Rings for an offer found by polling, in case its FCM push was missed. The notifier
     * ignores offers it already alerted for, so a push plus a poll ring only once.
     */
    private fun ringForOffer(assignment: DeliveryAssignment) {
        if (_currentPartner.value?.isOnline != true) return
        OrderAlertNotifier.show(
            context,
            OrderAlert(
                assignmentId = assignment.id,
                body = "Order #${assignment.orderNumber}".takeIf { assignment.orderNumber.isNotBlank() }.orEmpty(),
                storeName = assignment.storeName,
                storeAddress = assignment.storeAddress,
                customerAddress = assignment.customerAddress,
                paymentMode = assignment.paymentMode,
                totalAmount = assignment.totalAmount.toLong().toString(),
                deliveryFee = assignment.deliveryFee.toLong().toString(),
                expiresAtIso = assignment.expiresAt
            )
        )
    }

    fun isAssignmentExpired(assignment: DeliveryAssignment): Boolean {
        val now = ServerClock.now()
        val expiresAt = parseIsoMillis(assignment.expiresAt)
        if (expiresAt != null) return now >= expiresAt
        // Server did not set expires_at: fall back to the offer window from creation time.
        val createdAt = parseIsoMillis(assignment.assignedAt) ?: parseIsoMillis(assignment.createdAt) ?: return false
        return now - createdAt >= assignment.expiresInSeconds.coerceAtLeast(30) * 1000L
    }

    private val _earnings = MutableStateFlow<List<DeliveryEarning>>(emptyList())
    val earnings: StateFlow<List<DeliveryEarning>> = _earnings.asStateFlow()

    private val _cashLedger = MutableStateFlow<List<CashLedgerEntry>>(emptyList())
    val cashLedger: StateFlow<List<CashLedgerEntry>> = _cashLedger.asStateFlow()

    private val _cashStatus = MutableStateFlow<CashStatus?>(null)
    val cashStatus: StateFlow<CashStatus?> = _cashStatus.asStateFlow()

    private val _paymentRequests = MutableStateFlow<List<PaymentRequest>>(emptyList())
    val paymentRequests: StateFlow<List<PaymentRequest>> = _paymentRequests.asStateFlow()

    private val _bankDetails = MutableStateFlow<DeliveryPartnerBankDetails?>(null)
    val bankDetails: StateFlow<DeliveryPartnerBankDetails?> = _bankDetails.asStateFlow()

    private val _notifications = MutableStateFlow<List<InAppNotification>>(emptyList())
    val notifications: StateFlow<List<InAppNotification>> = _notifications.asStateFlow()

    private val _reviews = MutableStateFlow<List<DeliveryPartnerReview>>(emptyList())
    val reviews: StateFlow<List<DeliveryPartnerReview>> = _reviews.asStateFlow()

    private val _lastUpdatedLocation = MutableStateFlow<Pair<Double, Double>?>(null)
    val lastUpdatedLocation: StateFlow<Pair<Double, Double>?> = _lastUpdatedLocation.asStateFlow()

    private var pollingJob: Job? = null
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // ---- Last known data on disk: shown at once on start, replaced by the fresh data a moment later ----
    private val snapshots = com.example.data.local.SnapshotCache(context, moshi)
    private fun listType(c: Class<*>) = com.squareup.moshi.Types.newParameterizedType(List::class.java, c)

    init {
        val uid = prefs.userId
        if (!uid.isNullOrBlank() && prefs.approvalStatus.equals("approved", ignoreCase = true)) {
            try {
                // pending offers are time-sensitive: only settled deliveries come from the disk
                snapshots.load<List<DeliveryAssignment>>(uid, "assignments", listType(DeliveryAssignment::class.java))
                    ?.filter { !it.status.equals("assigned", ignoreCase = true) }?.takeIf { it.isNotEmpty() }?.let { _assignments.value = it }
                snapshots.load<List<DeliveryEarning>>(uid, "earnings", listType(DeliveryEarning::class.java))?.let { _earnings.value = it }
                snapshots.load<List<CashLedgerEntry>>(uid, "ledger", listType(CashLedgerEntry::class.java))?.let { _cashLedger.value = it }
                snapshots.load<CashStatus>(uid, "cashStatus", CashStatus::class.java)?.let { _cashStatus.value = it }
                snapshots.load<List<PaymentRequest>>(uid, "payouts", listType(PaymentRequest::class.java))?.let { _paymentRequests.value = it }
                snapshots.load<DeliveryPartnerBankDetails>(uid, "bank", DeliveryPartnerBankDetails::class.java)?.let { _bankDetails.value = it }
                snapshots.load<List<InAppNotification>>(uid, "notifications", listType(InAppNotification::class.java))?.let { _notifications.value = it }
                snapshots.load<List<DeliveryPartnerReview>>(uid, "reviews", listType(DeliveryPartnerReview::class.java))?.let { _reviews.value = it }
            } catch (e: Exception) { Log.w("SupabaseRepo", "Snapshot preload failed: ${e.message}") }
        }
        // every change of a list is written back (a second after the last one), so the next start is instant too
        fun <T> keep(flow: StateFlow<T>, key: String, type: java.lang.reflect.Type) {
            coroutineScope.launch {
                flow.drop(1).debounce(1_000L).collect { v ->
                    val id = prefs.userId
                    if (!id.isNullOrBlank() && v != null && prefs.token != null) snapshots.save(id, key, type, v)
                }
            }
        }
        keep(_assignments, "assignments", listType(DeliveryAssignment::class.java))
        keep(_earnings, "earnings", listType(DeliveryEarning::class.java))
        keep(_cashLedger, "ledger", listType(CashLedgerEntry::class.java))
        keep(_cashStatus, "cashStatus", CashStatus::class.java)
        keep(_paymentRequests, "payouts", listType(PaymentRequest::class.java))
        keep(_bankDetails, "bank", DeliveryPartnerBankDetails::class.java)
        keep(_notifications, "notifications", listType(InAppNotification::class.java))
        keep(_reviews, "reviews", listType(DeliveryPartnerReview::class.java))
    }

    private fun createApiService(baseUrl: String): SupabaseApiService {
        val formattedUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(formattedUrl)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(SupabaseApiService::class.java)
    }

    // ==========================================
    // AUTHENTICATION & PROFILE
    // ==========================================

    private fun handleSessionSuccess(json: JSONObject) {
        val token = json.optString("access_token", null)
        val refreshToken = json.optString("refresh_token", null)
        val expiresIn = json.optLong("expires_in", 3600L)
        prefs.saveSessionTokens(token, refreshToken, System.currentTimeMillis() + (expiresIn * 1000L))

        val userObj = json.optJSONObject("user")
        val userId = userObj?.optString("id") ?: json.optString("id")
        if (!userId.isNullOrEmpty()) {
            prefs.userId = userId
        }
    }

    /** The server really refused the session: the rider has to log in again. A bad network never gives this. */
    class SessionExpiredException : Exception("Your session expired, please log in again")

    /** Tests only: where the refresh call goes. Production always uses the fixed backend address. */
    internal var refreshBaseUrlForTests: String? = null

    enum class RefreshOutcome { OK, EXPIRED, TRANSIENT }

    // A refresh request must never be sent twice by the HTTP layer: the second one would carry a token the server has
    // already rotated, and the server then ends the whole session.
    private val refreshClient: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    }

    /**
     * The only place that rotates the refresh token (one lock for the whole app).
     * OK = a valid token is stored. EXPIRED = the server refused the session. TRANSIENT = no network / server busy:
     * the session is NOT lost, try again later.
     */
    private suspend fun refreshOutcome(staleAccessToken: String? = null): RefreshOutcome = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            // somebody else refreshed while this call waited for the lock
            if (staleAccessToken != null && !prefs.token.isNullOrBlank() && prefs.token != staleAccessToken && !prefs.isSessionExpiringSoon()) {
                return@withLock RefreshOutcome.OK
            }
            val used = prefs.refreshToken
            if (used.isNullOrBlank()) return@withLock RefreshOutcome.EXPIRED
            try {
                val base = (refreshBaseUrlForTests ?: prefs.customSupabaseUrl).let { if (it.endsWith("/")) it else "$it/" }
                val key = prefs.customSupabaseKey
                val req = okhttp3.Request.Builder().url("${base}auth/v1/token?grant_type=refresh_token")
                    .post(JSONObject().put("refresh_token", used).toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                    .header("apikey", key).header("Authorization", "Bearer $key")
                    .header("Content-Type", "application/json").header("Accept", "application/json").build()
                refreshClient.newCall(req).execute().use { res ->
                    val text = res.body?.string().orEmpty()
                    if (res.isSuccessful) {
                        val json = JSONObject(text)
                        if (json.optString("access_token").isBlank()) return@withLock RefreshOutcome.TRANSIENT
                        handleSessionSuccess(json)
                        _dataFetchError.value = null
                        Log.i("SupabaseRepo", "Session refreshed. Next expiry in ${json.optLong("expires_in", 3600L)}s")
                        return@withLock RefreshOutcome.OK
                    }
                    Log.w("SupabaseRepo", "Session refresh failed with HTTP ${res.code}")
                    if (res.code == 400 || res.code == 401 || res.code == 403) {
                        // a newer token was stored meanwhile (a login, another refresh): this failure is about the old one
                        val now = prefs.refreshToken
                        if (!now.isNullOrBlank() && now != used) return@withLock RefreshOutcome.OK
                        prefs.clearSession()
                        val msg = "Your session expired, please log in again"
                        _dataFetchError.value = msg
                        coroutineScope.launch { onSessionExpired?.invoke(msg) }
                        return@withLock RefreshOutcome.EXPIRED
                    }
                    return@withLock RefreshOutcome.TRANSIENT // 429 / 5xx: the server is busy, the session is fine
                }
            } catch (e: Exception) {
                Log.w("SupabaseRepo", "Session refresh: no network (${e.javaClass.simpleName})")
                RefreshOutcome.TRANSIENT // never log a rider out because the network blinked
            }
        }
    }

    suspend fun refreshSession(): Result<Boolean> = when (refreshOutcome()) {
        RefreshOutcome.OK -> Result.success(true)
        RefreshOutcome.EXPIRED -> Result.failure(SessionExpiredException())
        RefreshOutcome.TRANSIENT -> Result.failure(Exception("No connection. Please try again."))
    }

    /** A failed refresh after a 401: only a real refusal says "session expired"; a network blink only says "no connection". */
    private fun noteRefreshFailure(r: Result<Boolean>) {
        _dataFetchError.value = if (r.exceptionOrNull() is SessionExpiredException) "Your session expired, please log in again" else "No connection. Showing the last data."
    }

    suspend fun ensureValidSession(): Result<Boolean> = withContext(Dispatchers.IO) {
        val token = prefs.token
        val refreshToken = prefs.refreshToken
        if (token.isNullOrBlank() && refreshToken.isNullOrBlank()) {
            return@withContext Result.failure(Exception("No active session"))
        }

        // A token that is known to be valid for a while needs no check with the server (a stale one is renewed on the first 401).
        // This used to cost one extra round trip on every app start and every return to the app.
        if (!token.isNullOrBlank() && prefs.tokenExpiresAt > 0L && !prefs.isSessionExpiringSoon()) {
            return@withContext Result.success(true)
        }

        // Proactively refresh if expiring soon or already expired
        if (prefs.isSessionExpiringSoon() && !refreshToken.isNullOrBlank()) {
            Log.d("SupabaseRepo", "Session is expiring soon or expired, refreshing proactively...")
            val refreshResult = refreshSession()
            if (refreshResult.isSuccess) {
                return@withContext Result.success(true)
            }
            // only a real refusal ends the session; with no network the rider stays in with the saved login
            if (refreshResult.exceptionOrNull() is SessionExpiredException) return@withContext refreshResult
        }

        // Validate token by pinging auth/v1/user
        if (!token.isNullOrBlank()) {
            try {
                val userRes = apiService.getUser(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token"
                )
                if (userRes.isSuccessful) {
                    return@withContext Result.success(true)
                } else if (userRes.code() == 401) {
                    Log.w("SupabaseRepo", "Access token invalid (401), attempting refresh...")
                    val again = refreshSession()
                    return@withContext if (again.isSuccess || again.exceptionOrNull() !is SessionExpiredException) Result.success(true) else again
                }
            } catch (e: Exception) {
                Log.w("SupabaseRepo", "Could not verify session online: ${e.message}")
            }
        }

        Result.success(true)
    }

    fun formatE164Phone(input: String): String {
        val trimmed = input.trim()
        val digits = trimmed.filter { it.isDigit() }
        return when {
            digits.length == 10 -> "+91$digits"
            digits.length > 10 && digits.startsWith("91") -> "+$digits"
            trimmed.startsWith("+") -> "+$digits"
            else -> "+91${digits.takeLast(10)}"
        }
    }

    suspend fun signUpWithPhone(phone: String, password: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val formattedPhone = formatE164Phone(phone)
            prefs.userPhone = formattedPhone
            val response = apiService.signUp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf("phone" to formattedPhone, "password" to password)
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                handleSessionSuccess(json)
                Result.success(true)
            } else {
                val errorBody = response.errorBody()?.string()
                val errorMsg = try {
                    if (errorBody != null) {
                        val obj = JSONObject(errorBody)
                        obj.optString("msg", obj.optString("message", obj.optString("error_description", "Sign up failed")))
                    } else "Sign up failed"
                } catch (e: Exception) {
                    errorBody ?: "Sign up failed"
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Sign up request failed. Please check network connection."))
        }
    }

    suspend fun verifyPhoneOtp(phone: String, otp: String): Result<DeliveryPartner?> = withContext(Dispatchers.IO) {
        try {
            val formattedPhone = formatE164Phone(phone)
            val response = apiService.verifyOtp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf(
                    "phone" to formattedPhone,
                    "token" to otp.trim(),
                    "type" to "sms"
                )
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                handleSessionSuccess(json)
                prefs.userPhone = formattedPhone
            } else {
                val errorBody = response.errorBody()?.string()
                val errorMsg = try {
                    if (errorBody != null) {
                        val obj = JSONObject(errorBody)
                        obj.optString("msg", obj.optString("message", obj.optString("error_description", "Invalid SMS OTP code")))
                    } else "Invalid SMS OTP code"
                } catch (e: Exception) {
                    errorBody ?: "Invalid SMS OTP code"
                }
                return@withContext Result.failure(Exception(errorMsg))
            }

            val finalUserId = prefs.userId
            if (finalUserId.isNullOrEmpty()) {
                return@withContext Result.failure(Exception("Verification failed: no user ID received from server."))
            }

            // Check if partner profile exists for this userId in Supabase
            val partnerResult = checkPartnerProfile(finalUserId, "", formattedPhone)
            Result.success(partnerResult)
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Verification failed. Please check your SMS code."))
        }
    }

    suspend fun signInWithPhonePassword(phone: String, password: String): Result<DeliveryPartner?> = withContext(Dispatchers.IO) {
        try {
            val formattedPhone = formatE164Phone(phone)
            val response = apiService.signInWithPassword(
                apiKey = prefs.customSupabaseKey,
                body = mapOf(
                    "phone" to formattedPhone,
                    "password" to password
                )
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                val token = json.optString("access_token", null)
                val userObj = json.optJSONObject("user")
                val userId = userObj?.optString("id") ?: json.optString("id")

                if (token.isNullOrEmpty() || userId.isNullOrEmpty()) {
                    return@withContext Result.failure(Exception("Login failed: invalid session returned by server."))
                }

                handleSessionSuccess(json)
                prefs.userPhone = formattedPhone

                val partner = checkPartnerProfile(userId, "", formattedPhone)
                Result.success(partner)
            } else {
                val errorBody = response.errorBody()?.string()
                val errorMsg = try {
                    if (errorBody != null) {
                        val obj = JSONObject(errorBody)
                        obj.optString("error_description", obj.optString("msg", obj.optString("message", "Invalid mobile number or password")))
                    } else "Invalid mobile number or password"
                } catch (e: Exception) {
                    errorBody ?: "Invalid mobile number or password"
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(Exception("Failed to connect to backend: ${e.message}"))
        }
    }

    suspend fun resendPhoneOtp(phone: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.resendOtp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf("phone" to formatE164Phone(phone), "type" to "sms")
            )
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not resend the code")))
        } catch (e: Exception) {
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    /** Sends a one-time login code to an existing account (used for password reset). */
    suspend fun requestPasswordResetOtp(phone: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.requestLoginOtp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf("phone" to formatE164Phone(phone), "create_user" to false)
            )
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not send the reset code")))
        } catch (e: Exception) {
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    /** Verifies the reset code (this signs the user in) and then sets the new password. */
    suspend fun resetPasswordWithOtp(phone: String, otp: String, newPassword: String): Result<DeliveryPartner?> =
        withContext(Dispatchers.IO) {
            val verified = verifyPhoneOtp(phone, otp)
            if (verified.isFailure) return@withContext verified
            try {
                val response = apiService.updateUser(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = bearer(),
                    body = mapOf("password" to newPassword)
                )
                if (response.isSuccessful) verified
                else Result.failure(Exception(errorMessage(response, "Could not update password")))
            } catch (e: Exception) {
                Result.failure(Exception("Network error: ${e.message}"))
            }
        }

    suspend fun signUpWithEmail(email: String, password: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            prefs.userEmail = email
            val response = apiService.signUpWithEmail(
                apiKey = prefs.customSupabaseKey,
                body = mapOf("email" to email, "password" to password)
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                handleSessionSuccess(json)
                Result.success(true)
            } else {
                val errorBody = response.errorBody()?.string()
                val errorMsg = try {
                    if (errorBody != null) {
                        val obj = JSONObject(errorBody)
                        obj.optString("msg", obj.optString("message", obj.optString("error_description", "Sign up failed")))
                    } else "Sign up failed"
                } catch (e: Exception) {
                    errorBody ?: "Sign up failed"
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Sign up request failed. Please check network connection."))
        }
    }

    suspend fun verifyEmailOtp(email: String, otp: String, type: String = "signup"): Result<DeliveryPartner?> = withContext(Dispatchers.IO) {
        try {
            // Try verification with 'signup', then fallback to 'email' if needed
            val response = apiService.verifyOtp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf(
                    "email" to email,
                    "token" to otp,
                    "type" to type
                )
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                handleSessionSuccess(json)
                prefs.userEmail = email
            } else {
                val res2 = apiService.verifyOtp(
                    apiKey = prefs.customSupabaseKey,
                    body = mapOf(
                        "email" to email,
                        "token" to otp,
                        "type" to "email"
                    )
                )
                if (res2.isSuccessful && res2.body() != null) {
                    val raw2 = res2.body()!!.string()
                    val json2 = JSONObject(raw2)
                    handleSessionSuccess(json2)
                    prefs.userEmail = email
                } else {
                    val errorBody = res2.errorBody()?.string() ?: response.errorBody()?.string()
                    val errorMsg = try {
                        if (errorBody != null) {
                            val obj = JSONObject(errorBody)
                            obj.optString("msg", obj.optString("message", obj.optString("error_description", "Invalid OTP code")))
                        } else "Invalid OTP code"
                    } catch (e: Exception) {
                        errorBody ?: "Invalid OTP code"
                    }
                    return@withContext Result.failure(Exception(errorMsg))
                }
            }

            val finalUserId = prefs.userId
            if (finalUserId.isNullOrEmpty()) {
                return@withContext Result.failure(Exception("Verification failed: no user ID received from server."))
            }

            // Check if partner profile exists for this userId in Supabase
            val partnerResult = checkPartnerProfile(finalUserId, email, prefs.userPhone ?: "")
            Result.success(partnerResult)
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Verification failed. Please try again."))
        }
    }

    suspend fun signInWithEmailPassword(email: String, password: String): Result<DeliveryPartner?> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.signInWithPassword(
                apiKey = prefs.customSupabaseKey,
                body = mapOf(
                    "email" to email,
                    "password" to password
                )
            )

            if (response.isSuccessful && response.body() != null) {
                val raw = response.body()!!.string()
                val json = JSONObject(raw)
                val token = json.optString("access_token", null)
                val userObj = json.optJSONObject("user")
                val userId = userObj?.optString("id") ?: json.optString("id")

                if (token.isNullOrEmpty() || userId.isNullOrEmpty()) {
                    return@withContext Result.failure(Exception("Login failed: invalid session returned by server."))
                }

                handleSessionSuccess(json)
                prefs.userEmail = email

                val partner = checkPartnerProfile(userId, email, prefs.userPhone ?: "")
                Result.success(partner)
            } else {
                val errorBody = response.errorBody()?.string()
                val errorMsg = try {
                    if (errorBody != null) {
                        val obj = JSONObject(errorBody)
                        obj.optString("error_description", obj.optString("msg", obj.optString("message", "Invalid email or password")))
                    } else "Invalid email or password"
                } catch (e: Exception) {
                    errorBody ?: "Invalid email or password"
                }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(Exception("Failed to connect to backend: ${e.message}"))
        }
    }

    suspend fun resendEmailOtp(email: String, type: String = "signup"): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.resendOtp(
                apiKey = prefs.customSupabaseKey,
                body = mapOf("email" to email, "type" to type)
            )
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not resend the code")))
        } catch (e: Exception) {
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    suspend fun resetPasswordForEmail(email: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.recoverPassword(apiKey = prefs.customSupabaseKey, body = mapOf("email" to email))
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not send reset email")))
        } catch (e: Exception) {
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    suspend fun getFreshAuthUser(): Result<String> = withContext(Dispatchers.IO) {
        val token = prefs.token
        if (!token.isNullOrBlank()) {
            try {
                val response = apiService.getUser(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token"
                )
                if (response.isSuccessful && response.body() != null) {
                    val raw = response.body()!!.string()
                    val json = JSONObject(raw)
                    val realId = json.optString("id", "")
                    if (realId.isNotBlank()) {
                        prefs.userId = realId
                        return@withContext Result.success(realId)
                    }
                } else if (response.code() == 401) {
                    val refreshRes = refreshSession()
                    if (refreshRes.isSuccess) {
                        val newToken = prefs.token
                        if (!newToken.isNullOrBlank()) {
                            val retryRes = apiService.getUser(
                                apiKey = prefs.customSupabaseKey,
                                bearerToken = "Bearer $newToken"
                            )
                            if (retryRes.isSuccessful && retryRes.body() != null) {
                                val retryRaw = retryRes.body()!!.string()
                                val retryJson = JSONObject(retryRaw)
                                val retryId = retryJson.optString("id", "")
                                if (retryId.isNotBlank()) {
                                    prefs.userId = retryId
                                    return@withContext Result.success(retryId)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseRepo", "getFreshAuthUser online check error: ${e.message}")
            }
        }

        val cachedId = prefs.userId
        if (!cachedId.isNullOrBlank() && cachedId.matches(Regex("^[0-9a-fA-F-]{36}$"))) {
            return@withContext Result.success(cachedId)
        }

        Result.failure(Exception("Authentication session missing or invalid. Please log in or verify mobile OTP."))
    }

    suspend fun uploadKycDocument(
        documentType: String,
        fileBytes: ByteArray,
        contentType: String = "image/jpeg"
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            // Storage policy requires the first folder to be the caller's auth uid.
            val userId = getFreshAuthUser().getOrElse {
                return@withContext Result.failure(Exception("Please sign in again before uploading documents."))
            }
            val bucket = "delivery-partner-kyc-documents"
            val fileName = "${documentType}-${System.currentTimeMillis()}.jpg"
            val response = withTimeout(60_000L) {
                apiService.uploadStorageObject(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = bearer(),
                    contentType = contentType,
                    upsert = "true",
                    bucket = bucket,
                    folder = userId,
                    fileName = fileName,
                    fileBytes = fileBytes.toRequestBody(contentType.toMediaTypeOrNull())
                )
            }
            if (response.isSuccessful) {
                Result.success("$userId/$fileName")
            } else {
                Result.failure(Exception(errorMessage(response, "Document upload failed")))
            }
        } catch (e: TimeoutCancellationException) {
            Result.failure(Exception("Upload timed out. Please check your connection and retry."))
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "KYC upload exception: ${e.message}", e)
            Result.failure(Exception(e.message ?: "Document upload failed"))
        }
    }

    suspend fun verifyOtp(phone: String, otp: String): Result<DeliveryPartner?> = verifyPhoneOtp(phone, otp)

    suspend fun checkPartnerProfile(userId: String, email: String = "", phone: String = ""): DeliveryPartner? = withContext(Dispatchers.IO) {
        try {
            var response = apiService.getDeliveryPartnerByUserId(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                userIdFilter = "eq.$userId"
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getDeliveryPartnerByUserId(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        userIdFilter = "eq.$userId"
                    )
                }
            }
            if (response.isSuccessful) {
                val list = response.body()
                if (!list.isNullOrEmpty()) {
                    val partner = list.first()
                    savePartnerLocally(partner)
                    return@withContext partner
                } else {
                    // Confirmed: 0 rows found in delivery_partners for this user_id in the database!
                    Log.i("SupabaseRepo", "No remote delivery_partners record found for user_id=$userId; clearing stale local cache")
                    prefs.currentPartnerId = null
                    _currentPartner.value = null
                    return@withContext null
                }
            }
        } catch (e: Exception) {
            Log.d("SupabaseRepo", "Remote profile lookup failed, using local: ${e.message}")
        }

        // 1. If in-memory partner matches userId, return it
        val current = _currentPartner.value
        if (current != null && current.userId == userId) {
            return@withContext current
        }

        // 2. Fallback to locally saved partner profile in AppPreferences
        val savedPartnerId = prefs.currentPartnerId
        if (!savedPartnerId.isNullOrBlank()) {
            val restored = DeliveryPartner(
                id = savedPartnerId,
                userId = userId,
                name = prefs.partnerName.ifBlank { "Delivery Partner" },
                phone = prefs.userPhone.orEmpty(),
                cityId = "",
                vehicleType = prefs.partnerVehicleType.ifBlank { "bike" },
                vehicleNumber = prefs.partnerVehicleNumber,
                approvalStatus = prefs.approvalStatus,
                isOnline = prefs.onlineState,
                isAvailable = prefs.availableState
            )
            _currentPartner.value = restored
            return@withContext restored
        }

        return@withContext null
    }

    /**
     * The partner's own delivery_partners row straight from the server (is_online,
     * last_location_at...). Null when it could not be read: unlike [checkPartnerProfile] this
     * never falls back to cached data, so callers can trust is_online.
     */
    suspend fun fetchOwnPartnerRow(): DeliveryPartner? = withContext(Dispatchers.IO) {
        val userId = prefs.userId ?: return@withContext null
        if (prefs.token.isNullOrBlank()) return@withContext null
        try {
            val response = apiService.getDeliveryPartnerByUserId(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                userIdFilter = "eq.$userId"
            )
            val partner = if (response.isSuccessful) response.body()?.firstOrNull() else null
            if (partner != null) savePartnerLocally(partner)
            partner
        } catch (e: Exception) {
            Log.d("SupabaseRepo", "Own partner row refresh failed: ${e.message}")
            null
        }
    }

    suspend fun refreshApprovalStatus(): Result<DeliveryPartner?> = withContext(Dispatchers.IO) {
        try {
            val userId = prefs.userId ?: return@withContext Result.success(null)
            val partner = checkPartnerProfile(userId, prefs.userEmail ?: "", prefs.userPhone ?: "")
            if (partner != null) {
                savePartnerLocally(partner)
            }
            Result.success(partner)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitOnboarding(
        name: String,
        phone: String,
        vehicleType: String,
        vehicleNumber: String,
        cityId: String = "a5cd2248-f0f9-41b4-ad54-a31293a8257f",
        aadharUrl: String?,
        licenceUrl: String?
    ): Result<DeliveryPartner> = withContext(Dispatchers.IO) {
        try {
            // 1. Fetch fresh authenticated user from Supabase session
            var token = prefs.token
            var userId = prefs.userId

            val freshUserRes = getFreshAuthUser()
            if (freshUserRes.isSuccess) {
                val realId = freshUserRes.getOrNull()
                if (!realId.isNullOrBlank()) {
                    userId = realId
                }
                token = prefs.token
            }

            if (token.isNullOrBlank() || userId.isNullOrBlank()) {
                val err = "You must be authenticated before submitting your application. Please verify your phone number or sign in again."
                Log.e("SupabaseRepo", "Delivery partner submit error: $err")
                return@withContext Result.failure(Exception(err))
            }

            // 2. Validate required fields
            if (name.isBlank()) {
                return@withContext Result.failure(Exception("Full name is required"))
            }
            if (vehicleType.isBlank()) {
                return@withContext Result.failure(Exception("Vehicle type is required"))
            }
            if (aadharUrl.isNullOrBlank()) {
                return@withContext Result.failure(Exception("Aadhaar document URL is required"))
            }

            // 3. Normalize fields to match database schema constraints
            val normalizedVehicle = when (vehicleType.lowercase()) {
                "electric scooter", "ev" -> "ev"
                "bicycle", "cycle" -> "cycle"
                "petrol scooter", "scooter" -> "scooter"
                else -> "bike"
            }

            if (!cityId.matches(Regex("^[0-9a-fA-F-]{36}$"))) {
                return@withContext Result.failure(Exception("Please select your delivery city"))
            }
            val validCityId = cityId

            val effectiveVehicleNumber = if (normalizedVehicle == "cycle" && vehicleNumber.isBlank()) {
                "CYCLE"
            } else {
                vehicleNumber.trim().uppercase()
            }

            val effectiveLicenceUrl = when {
                !licenceUrl.isNullOrBlank() -> licenceUrl
                normalizedVehicle == "cycle" -> "cycle_exempt"
                else -> return@withContext Result.failure(Exception("Driving licence document is required"))
            }
            // Only accept documents that were really uploaded to this user's storage folder.
            if (!aadharUrl.startsWith("$userId/") ||
                (effectiveLicenceUrl != "cycle_exempt" && !effectiveLicenceUrl.startsWith("$userId/"))
            ) {
                return@withContext Result.failure(Exception("Please upload your KYC documents again"))
            }

            // 4a. Update user role in `profiles` to 'delivery_partner'
            // If RLS on delivery_partners requires profiles.role = 'delivery_partner',
            // inserting into delivery_partners will fail if the role isn't updated first!
            try {
                val profileUpdatePayload = mapOf(
                    "role" to "delivery_partner",
                    "full_name" to name.trim(),
                    "phone" to phone.trim(),
                    "updated_at" to currentIsoTimestamp()
                )
                val profResponse = apiService.updateProfile(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token",
                    idFilter = "eq.$userId",
                    body = profileUpdatePayload
                )
                Log.i("SupabaseRepo", "Updated profiles.role to delivery_partner: HTTP ${profResponse.code()}")
            } catch (e: Exception) {
                Log.w("SupabaseRepo", "Warning updating profiles.role: ${e.message}")
            }

            // 4b. Exact payload matching Supabase delivery_partners table schema
            val insertPayload = mutableMapOf<String, Any>(
                "user_id" to userId,
                "name" to name.trim(),
                "vehicle_type" to normalizedVehicle,
                "vehicle_number" to effectiveVehicleNumber,
                "city_id" to validCityId,
                "aadhar_document_url" to aadharUrl,
                "driving_licence_url" to effectiveLicenceUrl
            )

            Log.i("SupabaseRepo", "Submitting delivery_partners insert for user_id=$userId city_id=$validCityId vehicle_type=$normalizedVehicle")

            // 5. Execute remote database insert and inspect HTTP status & body
            val response = try {
                apiService.createDeliveryPartner(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token",
                    prefer = "return=representation",
                    partnerData = insertPayload
                )
            } catch (e: Exception) {
                Log.e("SupabaseRepo", "Delivery partner submit network exception: ${e.message}", e)
                return@withContext Result.failure(Exception("Network error submitting application: ${e.message}"))
            }

            if (response.isSuccessful) {
                val responseBodyString = response.body()?.string().orEmpty()
                Log.i("SupabaseRepo", "Delivery partner insert successful: $responseBodyString")

                var partnerId = UUID.randomUUID().toString()
                var approvalStatus = "pending"
                try {
                    if (responseBodyString.isNotBlank() && responseBodyString != "[]") {
                        val jsonArray = JSONArray(responseBodyString)
                        if (jsonArray.length() > 0) {
                            val item = jsonArray.getJSONObject(0)
                            partnerId = item.optString("id", partnerId)
                            approvalStatus = item.optString("approval_status", "pending")
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseRepo", "Notice parsing insert response JSON: ${e.message}")
                }

                val createdPartner = DeliveryPartner(
                    id = partnerId,
                    userId = userId,
                    name = name.trim(),
                    phone = phone.trim(),
                    cityId = validCityId,
                    vehicleType = normalizedVehicle,
                    vehicleNumber = effectiveVehicleNumber,
                    aadharDocumentUrl = aadharUrl,
                    drivingLicenceUrl = effectiveLicenceUrl,
                    approvalStatus = approvalStatus,
                    rejectionReason = null,
                    isOnline = false,
                    isAvailable = true,
                    isVerified = false,
                    totalDeliveries = 0,
                    avgRating = 5.0,
                    createdAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                )

                // ONLY save locally and return success when the remote insert genuinely succeeded!
                savePartnerLocally(createdPartner)
                Result.success(createdPartner)
            } else if (response.code() == 409) {
                // Partner already exists in database; fetch existing record
                Log.i("SupabaseRepo", "Delivery partner already exists (HTTP 409), retrieving record...")
                val existing = checkPartnerProfile(userId, phone = phone)
                if (existing != null) {
                    savePartnerLocally(existing)
                    Result.success(existing)
                } else {
                    Result.failure(Exception("Application already exists for this account. Please log in."))
                }
            } else {
                val errorRaw = response.errorBody()?.string().orEmpty()
                val errorMsg = try {
                    if (errorRaw.isNotBlank()) {
                        val obj = JSONObject(errorRaw)
                        val message = obj.optString("message", "")
                        val details = obj.optString("details", "")
                        val hint = obj.optString("hint", "")
                        when {
                            message.isNotBlank() && details.isNotBlank() && details != "null" -> "$message ($details)"
                            message.isNotBlank() -> message
                            details.isNotBlank() && details != "null" -> details
                            hint.isNotBlank() && hint != "null" -> hint
                            else -> "Submission rejected by server (HTTP ${response.code()})"
                        }
                    } else {
                        "Submission rejected by server (HTTP ${response.code()})"
                    }
                } catch (e: Exception) {
                    errorRaw.ifBlank { "Submission rejected by server (HTTP ${response.code()})" }
                }

                Log.e("SupabaseRepo", "Delivery partner submit error: HTTP ${response.code()} -> $errorMsg")
                // Do NOT save locally and do NOT return success!
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "submitOnboarding unexpected error: ${e.message}", e)
            Result.failure(e)
        }
    }

    private fun savePartnerLocally(partner: DeliveryPartner) {
        prefs.currentPartnerId = partner.id
        prefs.partnerName = partner.name
        prefs.partnerVehicleType = partner.vehicleType
        prefs.partnerVehicleNumber = partner.vehicleNumber
        prefs.approvalStatus = partner.approvalStatus
        prefs.onlineState = partner.isOnline
        prefs.availableState = partner.isAvailable
        _currentPartner.value = partner
    }

    fun currentIsoTimestamp(): String {
        val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        return df.format(Date())
    }

    // ==========================================
    // ONLINE / AVAILABILITY / LIVE LOCATION
    // ==========================================

    /**
     * Goes online/offline through the `delivery_partner_set_online` RPC (which also checks the
     * partner is active). When going online with a real GPS fix the location is pushed too.
     * A missing fix is never replaced by made-up coordinates.
     */
    suspend fun setOnline(isOnline: Boolean, lat: Double? = null, lng: Double? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            // Fresh location first: the server only offers orders to partners whose
            // last_location_at is recent, so going online without it would receive nothing.
            if (isOnline && lat != null && lng != null) {
                updateLocation(lat, lng).onFailure {
                    return@withContext Result.failure(Exception(it.message ?: "Could not send your location"))
                }
            }
            val response = apiService.rpcSetOnline(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_online" to isOnline)
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not update online status")))
            }

            if (isOnline) {
                // set_online keeps the previous availability (offline clears it); a partner
                // coming online is available for new orders.
                setAvailability(true, online = true)
            }

            prefs.onlineState = isOnline
            _currentPartner.update { it?.copy(isOnline = isOnline, isAvailable = if (isOnline) true else it.isAvailable) }
            if (isOnline) fetchAssignments()
            Result.success(isOnline)
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "setOnline exception: ${e.message}", e)
            Result.failure(e)
        }
    }

    suspend fun setAvailability(isAvailable: Boolean, online: Boolean? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId
                ?: return@withContext Result.failure(Exception("Partner profile not loaded. Please refresh."))
            val isOnline = online ?: _currentPartner.value?.isOnline ?: prefs.onlineState
            val response = apiService.rpcSetAvailability(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_partner_id" to partnerId, "p_online" to isOnline, "p_available" to isAvailable)
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not update availability")))
            }
            if (response.body()?.string()?.trim() == "false") {
                return@withContext Result.failure(Exception("Partner profile not found"))
            }
            prefs.availableState = isAvailable
            _currentPartner.update { it?.copy(isAvailable = isAvailable) }
            Result.success(isAvailable)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateLocation(lat: Double, lng: Double): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.rpcUpdateLocation(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_lat" to lat, "p_lng" to lng)
            )
            if (!response.isSuccessful) {
                val msg = errorMessage(response, "Location update failed")
                Log.w("SupabaseRepo", "updateLocation failed: $msg")
                return@withContext Result.failure(Exception(msg))
            }
            _lastUpdatedLocation.value = Pair(lat, lng)
            val nowIso = currentIsoTimestamp()
            _currentPartner.update {
                it?.copy(latitude = lat, longitude = lng, lastLocationAt = nowIso, currentLat = lat, currentLng = lng)
            }
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==========================================
    // ASSIGNMENT FLOW (server RPCs are the source of truth)
    // ==========================================

    // "On the way" and "arrived" are app-side progress steps after pickup. The backend only
    // tracks accepted -> picked_up -> delivered, so these are kept locally per assignment.
    private val localStages = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun applyLocalStage(assignment: DeliveryAssignment): DeliveryAssignment {
        val stage = localStages[assignment.id]
        return when {
            assignment.status in TERMINAL_STATUSES -> {
                localStages.remove(assignment.id)
                assignment
            }
            stage != null && assignment.status in listOf("picked_up", "out_for_delivery") -> assignment.copy(status = stage)
            else -> assignment
        }
    }

    private fun updateLocalAssignment(id: String, transform: (DeliveryAssignment) -> DeliveryAssignment) {
        _assignments.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    suspend fun respondToAssignment(
        assignmentId: String,
        accept: Boolean,
        assignmentSnapshot: DeliveryAssignment? = null
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            // The RPC verifies ownership and that the offer is still in 'assigned' state, so a
            // stale/expired/cancelled offer cannot be accepted.
            val response = apiService.rpcRespondAssignment(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_assignment_id" to assignmentId, "p_accept" to accept)
            )
            // Stop the alert once the server has decided (success, or 4xx such as "already
            // processed"). A 5xx keeps it ringing so the partner can retry while the offer lasts.
            if (response.isSuccessful || response.code() in 400..499) dismissIncomingAlert(assignmentId)
            if (!response.isSuccessful) {
                val msg = errorMessage(response, if (accept) "Could not accept order" else "Could not decline order")
                Log.e("SupabaseRepo", "respondToAssignment($assignmentId, $accept) failed: $msg")
                fetchAssignments()
                return@withContext Result.failure(Exception(msg))
            }

            val newStatus = if (accept) "accepted" else "rejected"
            if (accept) {
                val existing = _assignments.value.find { it.id == assignmentId }
                    ?: assignmentSnapshot
                    ?: DeliveryAssignment(id = assignmentId)
                val updated = existing.copy(status = newStatus, acceptedAt = currentIsoTimestamp())
                _assignments.update { list ->
                    if (list.any { it.id == assignmentId }) list.map { if (it.id == assignmentId) updated else it }
                    else listOf(updated) + list
                }
                addNotification("Order Accepted", "Order #${updated.orderNumber.ifBlank { assignmentId.takeLast(6) }} accepted. Proceed to pickup.", "order")
            } else {
                _assignments.update { list -> list.filterNot { it.id == assignmentId } }
            }
            coroutineScope.launch { fetchAssignments() }
            Result.success(true)
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "respondToAssignment error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Declines an offer whose time ran out so the server reassigns it. The in-app card and the
     * full-screen screen can both time out; only the first call does anything.
     */
    suspend fun declineExpiredOffer(assignmentId: String) {
        if (assignmentId.isBlank() || isAssignmentHandled(assignmentId)) return
        markAssignmentHandled(assignmentId)
        cancelIncomingNotification(assignmentId)
        if (_incomingAssignmentAlert.value?.id == assignmentId) _incomingAssignmentAlert.value = null
        respondToAssignment(assignmentId, accept = false)
            .onFailure { Log.d("SupabaseRepo", "Expired offer decline: ${it.message}") }
    }

    // ---------- Quick Helper ----------

    /** Is this partner a helper (the Helper tab shows only then, or when helper bookings exist). */
    /** Raw JSON of the remote control data (banners, flags) for the partner app in this city; null on any problem. */
    suspend fun getRemoteConfigRaw(cityId: String?, versionCode: Int): String? = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val res = apiService.rpcRemoteConfig(prefs.customSupabaseKey, bearer(), mapOf("p_app" to "partner", "p_city_id" to cityId, "p_version_code" to versionCode))
            if (res.isSuccessful) res.body()?.string() else null
        } catch (e: Exception) { null }
    }

    suspend fun getIncentiveStatus(): Result<IncentiveStatus> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcIncentiveStatus(prefs.customSupabaseKey, bearer(), emptyMap())
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not load incentives")))
            Result.success(IncentiveStatus.from(JSONObject(response.body()?.string().orEmpty())))
        } catch (e: Exception) { Result.failure(e) }
    }

    /** Deposit, COD limit, proof-photo rule and the running / next slot. Null on failure (server not updated yet). */
    private val _workStatus = MutableStateFlow<WorkStatus?>(null)
    val workStatus: StateFlow<WorkStatus?> = _workStatus.asStateFlow()

    suspend fun fetchWorkStatus(): WorkStatus? = withContext(Dispatchers.IO) {
        if (prefs.token == null) return@withContext _workStatus.value
        try {
            ensureValidSession()
            val response = apiService.rpcWorkStatus(prefs.customSupabaseKey, bearer(), emptyMap())
            if (response.isSuccessful) {
                _workStatus.value = WorkStatus.from(JSONObject(response.body()?.string().orEmpty()))
            } else {
                Log.w("SupabaseRepo", errorMessage(response, "Work status unavailable"))
            }
        } catch (e: Exception) {
            Log.w("SupabaseRepo", "Work status fetch failed: ${e.message}")
        }
        _workStatus.value
    }

    suspend fun getShiftBoard(): Result<ShiftBoard> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcShiftBoard(prefs.customSupabaseKey, bearer(), emptyMap())
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not load slots")))
            Result.success(ShiftBoard.from(JSONObject(response.body()?.string().orEmpty())))
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun bookShift(slotId: String, date: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcBookShift(prefs.customSupabaseKey, bearer(), mapOf("p_slot_id" to slotId, "p_date" to date))
            if (response.isSuccessful) Result.success(Unit) else Result.failure(Exception(errorMessage(response, "Could not book this slot")))
        } catch (e: Exception) { Result.failure(e) }
    }

    /** Returns the new status: "cancelled" (free) or "late_cancelled" (penalty). */
    suspend fun cancelShift(bookingId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcCancelShift(prefs.customSupabaseKey, bearer(), mapOf("p_booking_id" to bookingId))
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not cancel this slot")))
            val status = try { JSONObject(response.body()?.string().orEmpty()).optString("status", "cancelled") } catch (e: Exception) { "cancelled" }
            Result.success(status)
        } catch (e: Exception) { Result.failure(e) }
    }

    /** Whether to invite this partner to join as a helper: (cityEnabled, helperEnabled, requestStatus). */
    suspend fun getHelperJoinInfo(): Result<Triple<Boolean, Boolean, String?>> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperJoinInfo(prefs.customSupabaseKey, bearer(), emptyMap())
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not load")))
            val o = JSONObject(response.body()?.string().orEmpty())
            Result.success(Triple(o.optBoolean("city_enabled"), o.optBoolean("helper_enabled"), if (o.isNull("request_status")) null else o.optString("request_status")))
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun requestHelperJoin(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperJoinRequest(prefs.customSupabaseKey, bearer(), emptyMap())
            if (response.isSuccessful) Result.success(Unit) else Result.failure(Exception(errorMessage(response, "Could not send the request")))
        } catch (e: Exception) { Result.failure(e) }
    }

    /** The city's helper categories with a tick on the ones this partner does; nothing ticked means every kind of job. */
    suspend fun getHelperTags(): Result<List<HelperTag>> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperTags(prefs.customSupabaseKey, bearer(), emptyMap())
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not load work types")))
            val arr = JSONObject(response.body()?.string().orEmpty()).optJSONArray("tags") ?: org.json.JSONArray()
            Result.success((0 until arr.length()).map { i -> arr.getJSONObject(i).let { HelperTag(it.getString("id"), it.optString("name"), it.optBoolean("selected")) } })
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun setHelperTags(ids: List<String>): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcSetHelperTags(prefs.customSupabaseKey, bearer(), mapOf("p_ids" to ids))
            if (response.isSuccessful) Result.success(Unit) else Result.failure(Exception(errorMessage(response, "Could not save")))
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun getHelperStatus(): Result<HelperStatusDto> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperStatus(prefs.customSupabaseKey, bearer(), emptyMap())
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception(errorMessage(response, "Could not load helper status")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getHelperSummary(): Result<HelperSummaryDto> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperSummary(prefs.customSupabaseKey, bearer(), emptyMap())
            val body = response.body()
            if (response.isSuccessful && body != null) Result.success(body)
            else Result.failure(Exception(errorMessage(response, "Could not load helper summary")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Open requests near this helper (empty unless the City Admin made this partner a helper). */
    suspend fun getHelperRequests(): Result<List<HelperJob>> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperRequests(prefs.customSupabaseKey, bearer(), emptyMap())
            if (response.isSuccessful) Result.success(response.body().orEmpty())
            else Result.failure(Exception(errorMessage(response, "Could not load helper requests")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** This helper's own recent bookings, newest first. */
    suspend fun getHelperBookings(): Result<List<HelperJob>> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperMyBookings(prefs.customSupabaseKey, bearer(), emptyMap())
            if (response.isSuccessful) Result.success(response.body().orEmpty())
            else Result.failure(Exception(errorMessage(response, "Could not load your bookings")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun acceptHelperRequest(id: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperAccept(prefs.customSupabaseKey, bearer(), mapOf("p_id" to id))
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not accept the request")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** action: on_the_way, start (customer's start code), complete (customer's end code), collected. */
    suspend fun updateHelperBooking(id: String, action: String, code: String? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val params = buildMap {
                put("p_id", id)
                put("p_action", action)
                if (code != null) put("p_code", code)
            }
            val response = apiService.rpcHelperUpdate(prefs.customSupabaseKey, bearer(), params)
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not update the booking")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Accept or decline the customer's request for more time. */
    suspend fun respondHelperExtension(extId: String, accept: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcHelperExtensionRespond(prefs.customSupabaseKey, bearer(), mapOf("p_ext_id" to extId, "p_accept" to accept))
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not answer the request")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** A link that opens the customer's reference photo for a few minutes. */
    suspend fun helperPhotoLink(path: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.signHelperPhoto(prefs.customSupabaseKey, bearer(), path, mapOf("expiresIn" to 600))
            if (!response.isSuccessful) return@withContext Result.failure(Exception("Could not open the photo"))
            val signed = JSONObject(response.body()?.string().orEmpty()).optString("signedURL")
            if (signed.isBlank()) return@withContext Result.failure(Exception("Could not open the photo"))
            val base = prefs.customSupabaseUrl.trimEnd('/')
            Result.success(if (signed.startsWith("http")) signed else "$base/storage/v1${if (signed.startsWith("/")) "" else "/"}$signed")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Proof photos go through their own client: the shared one gives up after 15 s, too short for a slow mobile network.
    private val proofClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    private val proofApi: SupabaseApiService by lazy {
        val url = prefs.customSupabaseUrl.let { if (it.endsWith("/")) it else "$it/" }
        Retrofit.Builder().baseUrl(url).client(proofClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi)).build()
            .create(SupabaseApiService::class.java)
    }

    /**
     * Called when the rider taps the photo button, while the camera app is opening: makes sure the login is fresh and opens the
     * connection to the storage server (TLS handshake), so the upload that follows the photo starts at once.
     */
    suspend fun prewarmProofUpload() = withContext(Dispatchers.IO) {
        try {
            withTimeout(5_000L) {
                ensureValidSession()
                val base = prefs.customSupabaseUrl.trimEnd('/')
                proofClient.newCall(okhttp3.Request.Builder().url("$base/storage/v1/").head().build()).execute().close()
            }
        } catch (e: Exception) {
            // only an optimisation: the upload itself still works
        }
    }

    // The last squeezed proof photo: a retry after a network failure must not squeeze the same picture again.
    @Volatile private var lastPacked: Pair<ByteArray, ByteArray>? = null

    // Proof photo upload to Supabase storage bucket 'delivery-proof-photos'
    suspend fun uploadProofPhoto(
        assignmentId: String,
        photoType: String,
        imageBytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val bucket = "delivery-proof-photos"
            val fileName = "${photoType}-${System.currentTimeMillis()}.jpg"
            val storagePath = "$assignmentId/$fileName"
            // About 30 KB: uploads fast on a weak network and the proof stays readable. If the photo cannot be shrunk for any
            // reason the original is sent: a delivery must never be blocked by this.
            val cached = lastPacked?.takeIf { it.first === imageBytes }?.second
            // A photo that already came through the fast camera path is small enough: no second squeeze (that was the slow part).
            val alreadySmall = imageBytes.size <= com.example.util.ImageCompressor.PROOF_FAST_ACCEPT_BYTES && com.example.util.ImageCompressor.looksLikeImage(imageBytes)
            val packed = if (alreadySmall) imageBytes else cached ?: withContext(Dispatchers.Default) {
                com.example.util.ImageCompressor.compress(imageBytes, com.example.util.ImageCompressor.PROOF_TARGET_BYTES)?.bytes ?: imageBytes
            }.also { lastPacked = imageBytes to it }
            val requestBody = packed.toRequestBody("image/jpeg".toMediaTypeOrNull())

            var lastError: String? = null
            for (attempt in 1..3) {
                try {
                    // A 30-50 KB photo needs seconds, not a minute: a stuck attempt gives up early and the next one starts on a fresh connection.
                    val response = withTimeout(25_000L) {
                        proofApi.uploadStorageObject(
                            apiKey = prefs.customSupabaseKey,
                            bearerToken = bearer(),
                            contentType = "image/jpeg",
                            upsert = "true",
                            bucket = bucket,
                            folder = assignmentId,
                            fileName = fileName,
                            fileBytes = requestBody
                        )
                    }
                    if (response.isSuccessful) return@withContext Result.success(storagePath)
                    lastError = errorMessage(response, "Upload failed")
                    Log.e("SupabaseRepo", "Proof photo upload error ($bucket/$storagePath): $lastError")
                    if (response.code() in 400..499 && response.code() != 408 && response.code() != 429) break // a retry cannot help
                } catch (e: TimeoutCancellationException) {
                    lastError = "Upload timed out. Please check your network connection and retry."
                } catch (e: java.io.IOException) {
                    lastError = e.message ?: "Network error"
                    Log.w("SupabaseRepo", "Proof photo upload attempt $attempt failed: $lastError")
                }
                if (attempt < 3) kotlinx.coroutines.delay(800L * attempt)
            }
            Result.failure(Exception(lastError ?: "Upload failed"))
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Proof photo upload exception: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Remembers an uploaded pickup photo locally. It is written to the assignment by the
     * `delivery_partner_pickup` RPC when the partner confirms pickup.
     */
    fun rememberPickupPhoto(assignmentId: String, photoPath: String) {
        updateLocalAssignment(assignmentId) { it.copy(pickupPhotoUrl = photoPath) }
    }

    /** Same as [rememberPickupPhoto] for the doorstep photo, saved by `delivery_partner_deliver`. */
    fun rememberDeliveredPhoto(assignmentId: String, photoPath: String) {
        updateLocalAssignment(assignmentId) { it.copy(deliveredPhotoUrl = photoPath) }
    }

    suspend fun markPickedUp(assignmentId: String, pickupPhotoUrl: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            // A blank photo is sent as "" : the server checks whether this city still requires one.
            if (pickupPhotoUrl.isBlank() && _workStatus.value?.requireProofPhotos != false) {
                return@withContext Result.failure(Exception("Pickup photo is required"))
            }
            ensureValidSession()
            val response = apiService.rpcPickup(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_assignment_id" to assignmentId, "p_pickup_photo_url" to pickupPhotoUrl)
            )
            if (!response.isSuccessful) {
                val msg = errorMessage(response, "Could not confirm pickup")
                Log.e("SupabaseRepo", "Confirm pickup error ($assignmentId): $msg")
                return@withContext Result.failure(Exception(msg))
            }

            // The returned row carries the delivery deadline the server restarts at pickup.
            val row = try {
                response.body()?.string()?.let { body ->
                    if (body.trimStart().startsWith("[")) org.json.JSONArray(body).optJSONObject(0) else JSONObject(body)
                }
            } catch (e: Exception) {
                null
            }
            fun JSONObject.text(key: String): String? = optString(key, "").takeIf { it.isNotBlank() && it != "null" }
            localStages.remove(assignmentId)
            updateLocalAssignment(assignmentId) {
                it.copy(
                    status = "picked_up",
                    pickedUpAt = row?.text("picked_up_at") ?: currentIsoTimestamp(),
                    pickupPhotoUrl = pickupPhotoUrl.ifBlank { it.pickupPhotoUrl },
                    estimatedDeliveryAt = row?.text("estimated_delivery_at") ?: it.estimatedDeliveryAt,
                    estimatedDeliveryMinutes = row?.text("estimated_delivery_minutes")?.toDoubleOrNull()?.toInt()
                        ?: it.estimatedDeliveryMinutes
                )
            }
            addNotification("Items Picked Up", "Items marked as picked up. Ready to start delivery to customer.", "order")
            Result.success(true)
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "markPickedUp error: ${e.message}", e)
            Result.failure(e)
        }
    }

    fun startDelivery(assignmentId: String): Result<Boolean> {
        localStages[assignmentId] = "out_for_delivery"
        updateLocalAssignment(assignmentId) { it.copy(status = "out_for_delivery") }
        addNotification("Out for Delivery", "Navigation active. Reach customer address safely.", "order")
        return Result.success(true)
    }

    fun arriveAtDrop(assignmentId: String): Result<Boolean> {
        localStages[assignmentId] = "arrived_drop"
        updateLocalAssignment(assignmentId) { it.copy(status = "arrived_drop") }
        return Result.success(true)
    }

    /**
     * Completes the delivery through `delivery_partner_deliver`, which verifies the customer OTP
     * on the server, settles earnings and records COD cash. Nothing is credited locally: after
     * success the ledgers are re-fetched from the server.
     */
    suspend fun completeDelivery(
        assignmentId: String,
        otp: String,
        deliveredPhotoUrl: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (deliveredPhotoUrl.isBlank() && _workStatus.value?.requireProofPhotos != false) {
                return@withContext Result.failure(Exception("Delivery proof photo is required"))
            }
            ensureValidSession()
            val response = apiService.rpcDeliverGroup(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf(
                    "p_assignment_id" to assignmentId,
                    "p_otp" to otp.trim(),
                    "p_delivered_photo_url" to deliveredPhotoUrl
                )
            )
            if (!response.isSuccessful) {
                // Server text is shown as-is, e.g. "Invalid delivery OTP".
                return@withContext Result.failure(Exception(errorMessage(response, "Could not complete delivery")))
            }

            // The server returns every assignment it completed (all shops of a multi-shop trip).
            val doneIds = try {
                val body = response.body()?.string().orEmpty()
                val arr = org.json.JSONArray(body)
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.takeIf { s -> s.isNotBlank() } }
            } catch (e: Exception) {
                emptyList()
            }.ifEmpty { listOf(assignmentId) }
            val target = _assignments.value.find { it.id == assignmentId }
            doneIds.forEach { id ->
                localStages.remove(id)
                updateLocalAssignment(id) {
                    it.copy(status = "delivered", deliveredAt = currentIsoTimestamp(), deliveredPhotoUrl = deliveredPhotoUrl.ifBlank { it.deliveredPhotoUrl })
                }
            }
            _currentPartner.update { it?.copy(totalDeliveries = it.totalDeliveries + doneIds.size) }
            addNotification(
                "Delivery Completed! 🎉",
                "Order ${target?.orderNumber.orEmpty()} successfully delivered.",
                "earning"
            )
            coroutineScope.launch {
                fetchEarnings()
                fetchCashLedger()
                fetchCashStatus()
                fetchAssignments()
                fetchWorkStatus()
            }
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun requestCashRemittance(amount: Double, note: String? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (amount <= 0.0) return@withContext Result.failure(Exception("Enter a valid amount"))
            val response = apiService.rpcRequestCashRemittance(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_amount" to amount, "p_note" to (note ?: "Cash remittance handover at hub"))
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not submit remittance request")))
            }
            fetchCashLedger()
            addNotification(
                "Remittance Request Submitted",
                "Cash remittance of ₹${amount.toInt()} requested. Awaiting hub manager confirmation.",
                "cash"
            )
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Reads the server's cash status; keeps the last value when offline or on error. */
    /** Customer's real GPS position captured when the order was placed (null if none / not allowed). */
    suspend fun getOrderLiveLocation(orderId: String): OrderLiveLocation? = withContext(Dispatchers.IO) {
        if (prefs.token == null || orderId.isBlank()) return@withContext null
        try {
            val response = apiService.getOrderLiveLocation(
                apiKey = prefs.customSupabaseKey, bearerToken = bearer(), orderIdFilter = "eq.$orderId"
            )
            response.body()?.firstOrNull()?.takeIf { response.isSuccessful && (it.lat != 0.0 || it.lng != 0.0) }
        } catch (e: Exception) {
            Log.w("SupabaseRepo", "Live location fetch failed: ${e.message}")
            null
        }
    }

    suspend fun fetchCashStatus(): CashStatus? = withContext(Dispatchers.IO) {
        if (prefs.token == null) return@withContext _cashStatus.value
        try {
            val response = apiService.rpcGetCashStatus(apiKey = prefs.customSupabaseKey, bearerToken = bearer())
            val body = response.body()
            if (response.isSuccessful && body != null) _cashStatus.value = body
            else Log.w("SupabaseRepo", errorMessage(response, "Cash status unavailable"))
        } catch (e: Exception) {
            Log.w("SupabaseRepo", "Cash status fetch failed: ${e.message}")
        }
        _cashStatus.value
    }

    /**
     * Submits the UPI transaction ID of a payment. [amount] null = the whole cash in hand (server decides); otherwise a custom
     * amount the server checks (smallest Rs 100, at most the cash held).
     */
    suspend fun submitCashSettlement(utr: String, amount: Double? = null): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val cleaned = utr.filterNot { it.isWhitespace() }.uppercase()
            if (cleaned.length < 6) {
                return@withContext Result.failure(Exception("Enter the UPI transaction ID (UTR) shown in your payment app"))
            }
            val response = if (amount == null) apiService.rpcSubmitCashSettlement(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_utr" to cleaned)
            ) else apiService.rpcSubmitCashSettlementAmount(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_utr" to cleaned, "p_amount" to com.example.util.roundRupees(amount).toString())
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not submit settlement")))
            }
            fetchCashStatus()
            fetchCashLedger()
            addNotification(
                "Settlement Submitted",
                "Your cash settlement (UTR $cleaned) is waiting for city admin verification.",
                "cash"
            )
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Starts the online payment of the cash in hand, or of [amount] (a custom part of it); the server checks the amount. */
    suspend fun createCashPayment(amount: Double? = null): Result<CashPayOrder> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val params = mutableMapOf("action" to "create")
            if (amount != null) params["amount"] = com.example.util.roundRupees(amount).toString()
            val response = apiService.partnerCashPayment(
                apiKey = prefs.customSupabaseKey, bearerToken = bearer(), params = params
            )
            val body = response.body()
            if (response.isSuccessful && body?.razorpayOrderId != null && !body.keyId.isNullOrBlank()) Result.success(body)
            else Result.failure(Exception(errorMessage(response, "Could not start the payment")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Asks the server to confirm a payment: "verify" with the Razorpay result, or "sync" (server asks Razorpay itself,
     * for a lost callback). On success the cash status is refreshed, which unblocks the partner.
     */
    suspend fun confirmCashPayment(params: Map<String, String>): Result<String> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.partnerCashPayment(
                apiKey = prefs.customSupabaseKey, bearerToken = bearer(), params = params
            )
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not confirm the payment")))
            }
            val result = body.result ?: "nothing"
            if (result == "paid" || result == "already_paid") {
                fetchCashStatus()
                fetchCashLedger()
                fetchWorkStatus()
            }
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Creates (or re-fetches) a door-step UPI QR for collecting a COD order online.
     * The amount is decided by the server from the order; money goes to the Sndmart account.
     */
    suspend fun createOrderQr(orderId: String): Result<OrderQrResponse> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.partnerOrderQr(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("order_id" to orderId, "action" to "create")
            )
            val body = response.body()
            if (response.isSuccessful && body?.imageUrl != null) {
                Result.success(body)
            } else {
                Result.failure(Exception(errorMessage(response, "Could not create the payment QR")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Asks the server whether the order's QR has been paid (also marks it paid if Razorpay confirms). */
    suspend fun checkOrderQrPaid(orderId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.partnerOrderQr(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("order_id" to orderId, "action" to "check")
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                if (body.isPaid) {
                    // Order is now online-paid: refresh so the "collect cash" step disappears.
                    coroutineScope.launch { fetchAssignments() }
                }
                Result.success(body.isPaid)
            } else {
                Result.failure(Exception(errorMessage(response, "Could not check payment")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** ONE QR for the whole multi-shop trip [orderId] belongs to (server adds up every unpaid order of the trip). */
    suspend fun createGroupQr(orderId: String): Result<OrderQrResponse> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.partnerGroupQr(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("order_id" to orderId, "action" to "create", "group" to true)
            )
            val body = response.body()
            if (response.isSuccessful && body?.imageUrl != null) Result.success(body)
            else Result.failure(Exception(errorMessage(response, "Could not create the payment QR")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Whether the trip's ONE QR has been paid (the server then marks every order of the trip paid online). */
    suspend fun checkGroupQrPaid(orderId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.partnerGroupQr(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("order_id" to orderId, "action" to "check", "group" to true)
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                if (body.isPaid) coroutineScope.launch { fetchAssignments() }
                Result.success(body.isPaid)
            } else {
                Result.failure(Exception(errorMessage(response, "Could not check payment")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** "Send OTP": the delivery code of [assignmentId] goes to the customer's WhatsApp. */
    suspend fun sendDeliveryOtp(assignmentId: String): Result<OtpSendResult> = withContext(Dispatchers.IO) {
        try {
            ensureValidSession()
            val response = apiService.rpcSendDeliveryOtp(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_assignment_id" to assignmentId)
            )
            if (!response.isSuccessful) return@withContext Result.failure(Exception(errorMessage(response, "Could not send the OTP")))
            val json = org.json.JSONObject(response.body()?.string().orEmpty().ifBlank { "{}" })
            Result.success(OtpSendResult(
                ok = json.optBoolean("ok", false),
                channel = json.optString("channel").takeIf { it.isNotBlank() },
                reason = json.optString("reason").takeIf { it.isNotBlank() },
                seconds = json.optInt("seconds", 0)
            ))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchCities(forceRefresh: Boolean = false): List<City> = withContext(Dispatchers.IO) {
        if (!forceRefresh && !cachedCities.isNullOrEmpty()) {
            return@withContext cachedCities!!
        }
        try {
            val response = apiService.getCities(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearerOrAnon()
            )
            val list = response.body()
            if (response.isSuccessful && !list.isNullOrEmpty()) {
                cachedCities = list
                return@withContext list
            }
        } catch (e: Exception) {
            Log.d("SupabaseRepo", "Cities fetch fallback: ${e.message}")
        }
        // No fake fallback city: onboarding waits until the real list loads.
        cachedCities.orEmpty()
    }

    // ==========================================
    // EARNINGS & PAYOUT RPCs
    // ==========================================

    /** Payout through `delivery_partner_request_payment`, which enforces the available balance. */
    suspend fun requestPayout(amount: Double): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (amount < MIN_PAYOUT_AMOUNT) {
                return@withContext Result.failure(Exception("Minimum payout amount is ₹${MIN_PAYOUT_AMOUNT.toInt()}"))
            }
            val response = apiService.rpcRequestPayment(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf("p_amount" to amount)
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not submit payout request")))
            }
            fetchPaymentRequests()
            addNotification("Payout Requested", "Your payout request of ₹${amount.toInt()} has been submitted.", "payout")
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getBankDetails(): Result<DeliveryPartnerBankDetails?> = withContext(Dispatchers.IO) {
        try {
            val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext Result.success(null)
            val response = apiService.getBankDetails(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                partnerIdFilter = "eq.$partnerId"
            )
            if (response.isSuccessful) {
                val details = response.body()?.firstOrNull()
                _bankDetails.value = details
                if (details != null) {
                    _currentPartner.update { current ->
                        current?.copy(
                            payoutMethod = details.payoutMethod ?: current.payoutMethod,
                            accountHolderName = details.accountHolderName ?: current.accountHolderName,
                            accountNumber = details.accountNumber ?: current.accountNumber,
                            ifscCode = details.ifscCode ?: current.ifscCode,
                            bankName = details.bankName ?: current.bankName,
                            upiId = details.upiId ?: current.upiId
                        )
                    }
                }
                Result.success(details)
            } else {
                Result.failure(Exception(errorMessage(response, "Failed to load bank details")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchBankDetails(): DeliveryPartnerBankDetails? = getBankDetails().getOrNull()

    suspend fun upsertBankDetails(
        payoutMethod: String,
        holderName: String,
        accountNumber: String,
        ifsc: String,
        bankName: String,
        upiId: String?
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.rpcUpsertBankDetails(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                params = mapOf(
                    "p_payout_method" to payoutMethod,
                    "p_account_holder_name" to holderName,
                    "p_account_number" to accountNumber,
                    "p_ifsc_code" to ifsc,
                    "p_bank_name" to bankName,
                    "p_upi_id" to upiId
                )
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception(errorMessage(response, "Could not save bank details")))
            }
            getBankDetails()
            addNotification("Bank Details Updated", "Your payout account was updated and is pending verification.", "info")
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun registerDeliveryPartnerFcmToken(fcmToken: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (fcmToken.isBlank()) {
                return@withContext Result.failure(Exception("FCM token is not available yet"))
            }
            prefs.fcmDeviceToken = fcmToken
            if (prefs.token.isNullOrBlank()) {
                // Registered after the next login.
                return@withContext Result.failure(Exception("Not signed in"))
            }

            ensureValidSession()
            val userId = getFreshAuthUser().getOrNull()
                ?: return@withContext Result.failure(Exception("No authenticated user_id"))

            val tokenData = mapOf(
                "user_id" to userId,
                "user_type" to "delivery_partner",
                "fcm_token" to fcmToken,
                "active" to true,
                "firebase_project" to "native"
            )

            val response = apiService.registerDeviceToken(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                prefer = "resolution=merge-duplicates",
                tokenData = tokenData
            )
            if (response.isSuccessful) {
                prefs.isFcmRegistered = true
                return@withContext Result.success(true)
            }

            val upsertError = errorMessage(response, "Upsert failed")
            Log.w("SupabaseRepo", "device_tokens upsert failed: $upsertError. Trying update.")
            val updateRes = apiService.updateDeviceToken(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                userIdFilter = "eq.$userId",
                userTypeFilter = "eq.delivery_partner",
                tokenData = tokenData
            )
            if (updateRes.isSuccessful) {
                prefs.isFcmRegistered = true
                return@withContext Result.success(true)
            }
            Result.failure(Exception("Failed to register device for order alerts: $upsertError"))
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Exception in registerDeliveryPartnerFcmToken: ${e.message}", e)
            Result.failure(e)
        }
    }

    /** Stops pushes to this device for the signed-out user. Must run before the session is cleared. */
    suspend fun deactivateDeviceToken(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val userId = prefs.userId
            if (userId.isNullOrBlank() || prefs.token.isNullOrBlank()) {
                prefs.isFcmRegistered = false
                return@withContext Result.success(false)
            }
            val response = apiService.updateDeviceToken(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearer(),
                userIdFilter = "eq.$userId",
                userTypeFilter = "eq.delivery_partner",
                tokenData = mapOf("active" to false)
            )
            prefs.isFcmRegistered = false
            if (response.isSuccessful) Result.success(true)
            else Result.failure(Exception(errorMessage(response, "Could not deactivate device token")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun dismissIncomingAlert() {
        _incomingAssignmentAlert.value = null
    }

    // ==========================================
    // BACKEND DATA FETCHING (REAL SUPABASE DATA)
    // ==========================================

    /**
     * page = 0 refreshes everything loaded so far (all pages up to [assignmentsPage]) so a
     * background refresh does not drop rows the user already scrolled to.
     */
    // The poll, the start-up load, a push and a return to the app can ask for the first page at the same moment: they share one request.
    private var firstPageInFlight: Deferred<List<DeliveryAssignment>>? = null

    suspend fun fetchAssignments(page: Int = 0, pageSize: Int = ASSIGNMENTS_PAGE_SIZE): List<DeliveryAssignment> {
        if (page != 0) return fetchAssignmentsNow(page, pageSize)
        firstPageInFlight?.takeIf { it.isActive }?.let { return it.await() }
        val job = coroutineScope.async { fetchAssignmentsNow(0, pageSize) }
        firstPageInFlight = job
        return try { job.await() } finally { if (firstPageInFlight === job) firstPageInFlight = null }
    }

    /**
     * Per-order details kept between assignment polls. Ids never read are always due; an open
     * order is due again after [openRefreshMs]; a finished order is read once.
     */
    private class OrderExtras<T : Any>(private val openRefreshMs: Long = 2 * 60_000L) {
        private val values = java.util.concurrent.ConcurrentHashMap<String, T>()
        private val fetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
        operator fun get(orderId: String): T? = values[orderId]
        fun due(ids: List<String>, open: Set<String>, now: Long): List<String> = ids.filter { id ->
            val at = fetchedAt[id]
            at == null || (id in open && now - at > openRefreshMs)
        }
        /** Marks every requested id as read (found or not) and keeps what came back. */
        fun store(requested: List<String>, found: Map<String, T>, now: Long) {
            requested.forEach { fetchedAt[it] = now }
            values.putAll(found)
        }
        fun clear() { values.clear(); fetchedAt.clear() }
    }

    private val orderRowCache = OrderExtras<OrderDbModel>()
    private val dropAddressCache = OrderExtras<CustomerAddressDbModel>()
    private val liveLocationCache = OrderExtras<OrderLiveLocation>()
    private val tripPayCache = OrderExtras<PartnerTripPay>()

    private suspend fun fetchAssignmentsNow(page: Int = 0, pageSize: Int = ASSIGNMENTS_PAGE_SIZE): List<DeliveryAssignment> = withContext(Dispatchers.IO) {
        val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _assignments.value
        val limit = if (page == 0) pageSize * (assignmentsPage + 1) else pageSize
        val offset = if (page == 0) 0 else page * pageSize
        try {
            var response = apiService.getAssignments(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                partnerIdFilter = "eq.$partnerId",
                limit = limit,
                offset = offset
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getAssignments(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        partnerIdFilter = "eq.$partnerId",
                        limit = limit,
                        offset = offset
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _assignments.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val rawList = response.body()!!
                _canLoadMoreAssignments.value = rawList.size >= limit

                val enrichedList = enrichAssignmentsBatch(rawList, _lastUpdatedLocation.value, token)
                    .map { applyLocalStage(it) }

                if (page == 0) {
                    _assignments.value = enrichedList
                    // Drop an offer that was taken back, cancelled or has expired on the server.
                    _incomingAssignmentAlert.value?.let { shown ->
                        val latest = enrichedList.find { it.id == shown.id }
                        if (latest != null && (latest.status != "assigned" || isAssignmentExpired(latest))) {
                            _incomingAssignmentAlert.value = null
                        }
                    }
                    // ...and stop any alert still ringing for it.
                    enrichedList
                        .filter { (it.status != "assigned" || isAssignmentExpired(it)) && OrderAlertNotifier.wasShown(it.id) }
                        .forEach { cancelIncomingNotification(it.id) }
                    val pending = enrichedList.firstOrNull {
                        it.status == "assigned" &&
                        !isAssignmentHandled(it.id) &&
                        !isAssignmentExpired(it)
                    }
                    if (pending != null && _incomingAssignmentAlert.value == null) {
                        _incomingAssignmentAlert.value = pending
                    }
                    if (pending != null) ringForOffer(pending)
                } else {
                    val combined = (_assignments.value + enrichedList).distinctBy { it.id }
                    _assignments.value = combined
                }

                _dataFetchError.value = null
                return@withContext _assignments.value
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch assignments error: $code")
                _dataFetchError.value = "Unable to sync deliveries from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch assignments from backend: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching deliveries"
        }
        _assignments.value
    }

    suspend fun loadMoreAssignments(): Boolean = withContext(Dispatchers.IO) {
        if (!_canLoadMoreAssignments.value || _isLoadingMoreAssignments.value) {
            return@withContext false
        }
        _isLoadingMoreAssignments.value = true
        try {
            val nextPage = assignmentsPage + 1
            val before = _assignments.value.size
            fetchAssignments(page = nextPage, pageSize = ASSIGNMENTS_PAGE_SIZE)
            val grew = _assignments.value.size > before
            if (grew) assignmentsPage = nextPage
            return@withContext grew
        } finally {
            _isLoadingMoreAssignments.value = false
        }
    }

    /**
     * BATCH enrichment of assignments — fixes N+1 queries (Rule 3).
     * Extracts embedded orders, vendors, customer addresses in one pass.
     * Full item details are only fetched on the Detail Screen (Rule 2).
     */
    private suspend fun enrichAssignmentsBatch(
        rawList: List<DeliveryAssignment>,
        partnerLocation: Pair<Double, Double>?,
        token: String
    ): List<DeliveryAssignment> {
        if (rawList.isEmpty()) return emptyList()

        // The partner is paid the city's earning per order (settle_delivered_order_earnings);
        // the order's delivery fee only applies when the city has not set one.
        val cityEarningPerOrder = (_cashStatus.value ?: fetchCashStatus())?.earningPerOrder

        // Order rows, drop address, order-time location and trip pay are read once per order and
        // kept: a finished order never changes and an open one is re-read at most every 2 minutes.
        // (Before, they were read again for every listed order on every poll - including orders
        // this partner may not see, e.g. offers they turned down, which never came back.)
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val openOrderIds = rawList.filter { it.status in OPEN_ASSIGNMENT_STATUSES }.map { it.orderId }.toSet()
        val listedOrderIds = rawList.map { it.orderId }.filter { it.isNotBlank() }.distinct()

        // Identify any assignments missing embedded orders, and batch fetch them if needed
        val missingOrderIds = orderRowCache.due(
            rawList.filter { it.orders == null && it.orderId.isNotBlank() }.map { it.orderId }.distinct(),
            openOrderIds, nowMs
        )
        if (missingOrderIds.isNotEmpty()) {
            try {
                val inQuery = "in.(${missingOrderIds.joinToString(",")})"
                val batchRes = apiService.getOrdersByIds(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token",
                    inFilter = inQuery
                )
                if (batchRes.isSuccessful && batchRes.body() != null) {
                    orderRowCache.store(missingOrderIds, batchRes.body()!!.associateBy { it.id }, nowMs)
                }
            } catch (e: Exception) {
                Log.d("SupabaseRepo", "Batch order fallback fetch error: ${e.message}")
            }
        }
        val fetchedOrdersMap = orderRowCache

        // The drop address comes without the customer's phone. When the embedded address is missing (the database hides
        // the raw address row from partners), fetch it with partner_order_addresses.
        val needAddressFor = dropAddressCache.due(
            rawList.mapNotNull { a -> (a.orders ?: fetchedOrdersMap[a.orderId])?.takeIf { it.customerAddresses == null }?.id }.distinct(),
            openOrderIds, nowMs
        )
        if (needAddressFor.isNotEmpty()) {
            try {
                val res = apiService.partnerOrderAddresses(
                    apiKey = prefs.customSupabaseKey,
                    bearerToken = "Bearer $token",
                    params = mapOf("p_order_ids" to needAddressFor)
                )
                if (res.isSuccessful) {
                    val found = res.body().orEmpty().associate { a ->
                        a.orderId to CustomerAddressDbModel(id = a.id ?: "", userId = a.userId, lat = a.lat, lng = a.lng, recipientName = a.recipientName, addressLine = a.addressLine, landmark = a.landmark, city = a.city, pincode = a.pincode)
                    }
                    dropAddressCache.store(needAddressFor, found, nowMs)
                }
            } catch (e: Exception) {
                Log.d("SupabaseRepo", "Drop address fetch error: ${e.message}")
            }
        }
        val addressByOrder = dropAddressCache

        // The customer's phone location from order time: this is where the order is delivered, not the saved address pin.
        try {
            val ids = liveLocationCache.due(listedOrderIds, openOrderIds, nowMs)
            if (ids.isNotEmpty()) {
                val res = apiService.getOrderLiveLocations(apiKey = prefs.customSupabaseKey, bearerToken = "Bearer $token", inFilter = "in.(${ids.joinToString(",")})")
                if (res.isSuccessful) {
                    val found = res.body().orEmpty()
                        .filter { l -> l.orderId != null && (l.lat != 0.0 || l.lng != 0.0) && (l.accuracyM == null || l.accuracyM <= 150.0) }
                        .associateBy { it.orderId!! }
                    liveLocationCache.store(ids, found, nowMs)
                }
            }
        } catch (e: Exception) {
            Log.d("SupabaseRepo", "Live locations fetch error: ${e.message}")
        }
        val liveByOrder = liveLocationCache

        // What each trip pays the partner (base + extra pickups + km), so the offer and the delivery screen show the real amount
        try {
            val ids = tripPayCache.due(listedOrderIds, openOrderIds, nowMs)
            if (ids.isNotEmpty()) {
                val res = apiService.partnerTripPays(apiKey = prefs.customSupabaseKey, bearerToken = "Bearer $token", params = mapOf("p_order_ids" to ids))
                if (res.isSuccessful) tripPayCache.store(ids, res.body().orEmpty().associateBy { it.orderId }, nowMs)
            }
        } catch (e: Exception) {
            Log.d("SupabaseRepo", "Trip pay fetch error: ${e.message}")
        }
        val tripPayByOrder = tripPayCache

        return rawList.map { assignment ->
            val order = assignment.orders ?: fetchedOrdersMap[assignment.orderId]
            val vendor = order?.vendors
            val customerAddress = order?.customerAddresses ?: order?.id?.let { addressByOrder[it] }
            val city = order?.cities

            // Determine pickup location
            val storeLat: Double
            val storeLng: Double
            val storeName: String
            val storeAddress: String
            val storePhone: String

            if (vendor != null && vendor.latitude != null && vendor.longitude != null) {
                storeLat = vendor.latitude
                storeLng = vendor.longitude
                storeName = vendor.name ?: assignment.storeName.ifBlank { "Vendor pickup location" }
                storeAddress = vendor.address ?: assignment.storeAddress.ifBlank { "Pickup address" }
                storePhone = vendor.phone ?: assignment.storePhone
            } else {
                val cLat = city?.centerLat ?: 15.8061517
                val cLng = city?.centerLng ?: 76.7650682
                val cName = city?.name ?: "Sindhanur"
                storeLat = assignment.storeLat ?: cLat
                storeLng = assignment.storeLng ?: cLng
                storeName = assignment.storeName.ifBlank { "Sndmart Hub ($cName)" }
                storeAddress = assignment.storeAddress.ifBlank { "Central DarkStore Dispatch, $cName" }
                storePhone = assignment.storePhone
            }

            // Determine drop location
            var customerLat: Double
            var customerLng: Double
            val customerName: String
            val customerPhone: String
            val customerAddressStr: String

            if (customerAddress != null && customerAddress.lat != null && customerAddress.lng != null) {
                customerLat = customerAddress.lat
                customerLng = customerAddress.lng
                customerName = customerAddress.recipientName ?: assignment.customerName.ifBlank { "Customer" }
                customerPhone = "" // never kept: calls go through the Sndmart masked number
                customerAddressStr = listOfNotNull(
                    customerAddress.addressLine,
                    customerAddress.landmark,
                    customerAddress.city,
                    customerAddress.pincode
                ).filter { it.isNotBlank() }.joinToString(", ").ifBlank { assignment.customerAddress.ifBlank { "Customer Delivery Address" } }
            } else {
                customerLat = assignment.customerLat ?: (storeLat + 0.008)
                customerLng = assignment.customerLng ?: (storeLng + 0.008)
                customerName = assignment.customerName.ifBlank { "Customer" }
                customerPhone = ""
                customerAddressStr = assignment.customerAddress.ifBlank { "Customer Delivery Destination" }
            }

            val live = liveByOrder[assignment.orderId]
            if (live != null) { customerLat = live.lat; customerLng = live.lng }

            val pickupDistKm = partnerLocation?.let { calculateDistanceKm(it.first, it.second, storeLat, storeLng) }
                ?: assignment.estimatedPickupDistanceKm
            val dropDistKm = calculateDistanceKm(storeLat, storeLng, customerLat, customerLng)

            val summary = assignment.itemsSummary.ifBlank { "Standard Delivery Package" }
            val count = assignment.itemCount.coerceAtLeast(1)

            assignment.copy(
                status = normalizeServerStatus(assignment),
                storeLat = storeLat,
                storeLng = storeLng,
                storeName = storeName,
                storeAddress = storeAddress,
                storePhone = storePhone,
                customerLat = customerLat,
                customerLng = customerLng,
                customerLocationLive = live != null,
                customerName = customerName,
                customerPhone = customerPhone,
                customerAddress = customerAddressStr,
                orderNumber = order?.orderNumber ?: assignment.orderNumber,
                totalAmount = (if (order?.advanceState == "paid") order.codAmount else null) ?: order?.totalAmount ?: assignment.totalAmount,
                deliveryFee = tripPayByOrder[assignment.orderId]?.total ?: cityEarningPerOrder ?: order?.deliveryFee ?: assignment.deliveryFee,
                paymentMode = order?.paymentMethod ?: assignment.paymentMode,
                paymentStatus = order?.paymentStatus ?: assignment.paymentStatus,
                estimatedPickupDistanceKm = pickupDistKm,
                estimatedDropDistanceKm = dropDistKm,
                itemsSummary = summary,
                itemCount = count,
                orders = order
            )
        }
    }

    /**
     * Older backend logic moves an assignment to 'out_for_delivery' as soon as the order
     * goes out, before the partner has photographed the pickup. Show it as 'accepted' so the
     * pickup step (photo + confirm) is still offered.
     */
    private fun normalizeServerStatus(assignment: DeliveryAssignment): String =
        if (assignment.status == "out_for_delivery" && assignment.pickupPhotoUrl.isNullOrBlank()) "accepted"
        else assignment.status

    suspend fun fetchOrderItems(orderId: String): List<OrderItem> = withContext(Dispatchers.IO) {
        if (orderId.isBlank()) return@withContext emptyList()
        try {
            val token = prefs.token ?: return@withContext emptyList()
            val response = apiService.getOrderItems(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                orderIdFilter = "eq.$orderId"
            )
            if (response.isSuccessful && response.body() != null) {
                val items = response.body()!!
                Log.i("SupabaseRepo", "fetchOrderItems: retrieved ${items.size} items for $orderId")
                return@withContext items
            } else {
                Log.e("SupabaseRepo", "fetchOrderItems error (HTTP ${response.code()}): ${response.errorBody()?.string()}")
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "fetchOrderItems exception: ${e.message}", e)
        }
        emptyList()
    }

    private fun calculateDistanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, results)
        val km = results[0] / 1000.0
        return Math.round(km * 10.0) / 10.0
    }

    suspend fun fetchEarnings(): List<DeliveryEarning> = withContext(Dispatchers.IO) {
        val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _earnings.value
        try {
            var response = apiService.getEarnings(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                partnerIdFilter = "eq.$partnerId"
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getEarnings(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        partnerIdFilter = "eq.$partnerId"
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _earnings.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val list = response.body()!!.map { earning ->
                    if (earning.source == "helper") {
                        earning.copy(orderNumber = if (earning.netEarning < 0) "Quick Helper commission" else "Quick Helper job")
                    } else if (earning.source == "weekly_incentive") {
                        earning.copy(orderNumber = "Weekly target bonus")
                    } else if (earning.source == "cash_adjust") {
                        earning.copy(orderNumber = "COD cash adjusted")
                    } else if (earning.source == "slot_guarantee") {
                        earning.copy(orderNumber = "Slot waiting top-up")
                    } else if (earning.source == "slot_penalty") {
                        earning.copy(orderNumber = "Slot penalty")
                    } else if (earning.orderNumber.isBlank() && !earning.orderId.isNullOrBlank()) {
                        earning.copy(orderNumber = "Order #${earning.orderId.takeLast(6).uppercase()}")
                    } else earning
                }
                _earnings.value = list
                _dataFetchError.value = null
                return@withContext list
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch earnings error: $code")
                _dataFetchError.value = "Unable to sync earnings from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch earnings from backend: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching earnings"
        }
        _earnings.value
    }

    suspend fun fetchCashLedger(): List<CashLedgerEntry> = withContext(Dispatchers.IO) {
        val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _cashLedger.value
        try {
            // Cash in hand is summed over the whole ledger, so fetch all rows, not one page.
            var response = apiService.getCashLedger(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                partnerIdFilter = "eq.$partnerId",
                limit = CASH_LEDGER_LIMIT
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getCashLedger(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        partnerIdFilter = "eq.$partnerId",
                        limit = CASH_LEDGER_LIMIT
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _cashLedger.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val list = response.body()!!.map { entry ->
                    entry.copy(
                        orderNumber = entry.orders?.orderNumber ?: entry.orderNumber,
                        notes = entry.note ?: entry.notes
                    )
                }
                _cashLedger.value = list
                _dataFetchError.value = null
                return@withContext list
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch cash ledger error: $code")
                _dataFetchError.value = "Unable to sync cash ledger from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch cash ledger from backend: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching cash ledger"
        }
        _cashLedger.value
    }

    suspend fun fetchPaymentRequests(): List<PaymentRequest> = withContext(Dispatchers.IO) {
        val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _paymentRequests.value
        try {
            var response = apiService.getPaymentRequests(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                partnerIdFilter = "eq.$partnerId"
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getPaymentRequests(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        partnerIdFilter = "eq.$partnerId"
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _paymentRequests.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val list = response.body()!!.map { req ->
                    val date = req.createdAt.ifBlank { req.requestedAt }
                    req.copy(requestedAt = date)
                }
                _paymentRequests.value = list
                _dataFetchError.value = null
                return@withContext list
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch payment requests error: $code")
                _dataFetchError.value = "Unable to sync payout requests from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch payment requests from backend: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching payment requests"
        }
        _paymentRequests.value
    }

    suspend fun fetchNotifications(): List<InAppNotification> = withContext(Dispatchers.IO) {
        val userId = prefs.userId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _notifications.value
        try {
            var response = apiService.getNotifications(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                userIdFilter = "eq.$userId"
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getNotifications(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        userIdFilter = "eq.$userId"
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _notifications.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val jsonString = response.body()!!.string()
                val jsonArray = JSONArray(jsonString)
                val list = mutableListOf<InAppNotification>()
                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    val id = obj.optString("id", "")
                    val uId = obj.optString("user_id", "")
                    val title = obj.optString("title", "Notification")
                    val body = obj.optString("body", "")
                    val dataObj = obj.optJSONObject("data")
                    val type = dataObj?.optString("type") ?: "info"
                    val isRead = obj.optBoolean("is_read", false)
                    val createdAt = obj.optString("created_at", "")
                    list.add(
                        InAppNotification(
                            id = id,
                            userId = uId,
                            title = title,
                            body = body,
                            message = body,
                            type = type,
                            isRead = isRead,
                            createdAt = createdAt
                        )
                    )
                }
                _notifications.value = list
                _dataFetchError.value = null
                return@withContext list
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch notifications error: $code")
                _dataFetchError.value = "Unable to sync notifications from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch notifications from backend: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching notifications"
        }
        _notifications.value
    }

    suspend fun fetchReviews(): List<DeliveryPartnerReview> = withContext(Dispatchers.IO) {
        val partnerId = _currentPartner.value?.id ?: prefs.currentPartnerId ?: return@withContext emptyList()
        val token = prefs.token ?: return@withContext _reviews.value
        try {
            var response = apiService.getReviews(
                apiKey = prefs.customSupabaseKey,
                bearerToken = "Bearer $token",
                partnerIdFilter = "eq.$partnerId"
            )
            if (response.code() == 401) {
                val refreshed = refreshSession()
                if (refreshed.isSuccess) {
                    val newToken = prefs.token.orEmpty()
                    response = apiService.getReviews(
                        apiKey = prefs.customSupabaseKey,
                        bearerToken = "Bearer $newToken",
                        partnerIdFilter = "eq.$partnerId"
                    )
                } else {
                    noteRefreshFailure(refreshed)
                    return@withContext _reviews.value
                }
            }

            if (response.isSuccessful && response.body() != null) {
                val list = response.body()!!.map { review ->
                    val reviewerName = review.profiles?.fullName ?: review.customerName ?: "Customer"
                    val commentText = review.comment ?: review.review
                    review.copy(
                        customerName = reviewerName,
                        comment = commentText,
                        review = commentText
                    )
                }
                _reviews.value = list
                _dataFetchError.value = null
                return@withContext list
            } else {
                val code = response.code()
                Log.w("SupabaseRepo", "Fetch reviews error: $code")
                _dataFetchError.value = "Unable to sync reviews from server (Code $code)"
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Failed to fetch reviews: ${e.message}")
            _dataFetchError.value = "Network connection error while fetching reviews"
        }
        _reviews.value
    }

    suspend fun fetchAllBackendData() = withContext(Dispatchers.IO) {
        _isDataLoading.value = true
        try {
            ensureValidSession()
            coroutineScope {
                // What the first screen needs goes first, alone, so it is not slowed by the rest on a weak network...
                val assignmentsDeferred = async { fetchAssignments(page = 0) }
                val cashStatusDeferred = async { fetchCashStatus() }
                // deposit gate and proof-photo rule decide what the first screen shows
                val workStatusDeferred = async { fetchWorkStatus() }
                awaitAll(assignmentsDeferred, cashStatusDeferred, workStatusDeferred)
                _isDataLoading.value = false
                // ...then the other tabs' data (earnings, payouts, notifications ...) follows in parallel.
                awaitAll(
                    async { fetchEarnings() },
                    async { fetchCashLedger() },
                    async { fetchPaymentRequests() },
                    async { fetchNotifications() },
                    async { fetchReviews() },
                    async { fetchBankDetails() }
                )
            }
        } finally {
            _isDataLoading.value = false
        }
    }

    fun clearData() {
        snapshots.clear()
        stopRealtimeWatcher()
        OrderAlertNotifier.cancelAll(context)
        localStages.clear()
        handledAssignmentIds.clear()
        orderRowCache.clear()
        dropAddressCache.clear()
        liveLocationCache.clear()
        tripPayCache.clear()
        assignmentsPage = 0
        _canLoadMoreAssignments.value = true
        _dataFetchError.value = null
        _currentPartner.value = null
        _assignments.value = emptyList()
        _incomingAssignmentAlert.value = null
        _earnings.value = emptyList()
        _cashLedger.value = emptyList()
        _cashStatus.value = null
        _workStatus.value = null
        _paymentRequests.value = emptyList()
        _bankDetails.value = null
        _notifications.value = emptyList()
        _reviews.value = emptyList()
        _lastUpdatedLocation.value = null
    }

    /**
     * Polls assignments every 30s while an approved partner is online. FCM pushes give the
     * instant alert; this is the safety net for missed pushes. Idempotent; started after login
     * and stopped on logout.
     */
    fun startRealtimeWatcher() {
        if (pollingJob?.isActive == true) return
        pollingJob = coroutineScope.launch {
            var tick = 0
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                val partner = _currentPartner.value
                if (partner != null && partner.isOnline && partner.approvalStatus.equals("approved", ignoreCase = true)) {
                    try {
                        // About once a minute re-read the own row: the server sets partners
                        // offline when their location goes stale (see MainViewModel).
                        if (++tick % 2 == 0) fetchOwnPartnerRow()
                        fetchAssignments()
                    } catch (e: Exception) {
                        Log.d("SupabaseRepo", "Assignment poll error: ${e.message}")
                    }
                }
            }
        }
    }

    fun stopRealtimeWatcher() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun addNotification(title: String, message: String, type: String) {
        val notif = InAppNotification(
            id = "notif_${System.currentTimeMillis()}",
            title = title,
            message = message,
            type = type,
            createdAt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        )
        _notifications.update { listOf(notif) + it }
    }

    suspend fun checkAppVersion(): AppVersionInfo? = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getAppVersions(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearerOrAnon(),
                platformFilter = "eq.delivery_partner_app"
            )
            if (response.isSuccessful && response.body() != null) {
                val jsonString = response.body()!!.string()
                val jsonArray = JSONArray(jsonString)
                if (jsonArray.length() > 0) {
                    val obj = jsonArray.getJSONObject(0)
                    val platform = obj.optString("platform", "delivery_partner_app")
                    val minVer = obj.optString("minimum_supported_version", null).takeIf { !it.isNullOrBlank() && it != "null" }
                    val latestVer = obj.optString("latest_version", null).takeIf { !it.isNullOrBlank() && it != "null" }
                    val force = obj.optBoolean("force_update", false)
                    val msg = obj.optString("update_message", null).takeIf { !it.isNullOrBlank() && it != "null" }
                    val download = obj.optString("download_url", null).takeIf { !it.isNullOrBlank() && it != "null" }
                    return@withContext AppVersionInfo(
                        platform = platform,
                        minimumSupportedVersion = minVer,
                        latestVersion = latestVer,
                        forceUpdate = force,
                        updateMessage = msg,
                        downloadUrl = download
                    )
                }
            } else {
                Log.d("SupabaseRepo", "getAppVersions response code: ${response.code()}")
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Error checking app version: ${e.message}")
        }
        null
    }

    suspend fun checkMaintenanceMode(): MaintenanceModeSetting? = withContext(Dispatchers.IO) {
        try {
            val response = apiService.getAppSetting(
                apiKey = prefs.customSupabaseKey,
                bearerToken = bearerOrAnon(),
                keyFilter = "eq.maintenance_mode"
            )
            if (response.isSuccessful && response.body() != null) {
                val jsonString = response.body()!!.string()
                val jsonArray = JSONArray(jsonString)
                if (jsonArray.length() > 0) {
                    val row = jsonArray.getJSONObject(0)
                    val valueObj = row.optJSONObject("value")
                    if (valueObj != null) {
                        val enabled = valueObj.optBoolean("enabled", false)
                        val message = valueObj.optString("message", null).takeIf { !it.isNullOrBlank() && it != "null" }
                        return@withContext MaintenanceModeSetting(enabled = enabled, message = message)
                    }
                    val valueStr = row.optString("value", "")
                    if (valueStr.isNotBlank()) {
                        try {
                            val parsed = JSONObject(valueStr)
                            val enabled = parsed.optBoolean("enabled", false)
                            val message = parsed.optString("message", null).takeIf { !it.isNullOrBlank() && it != "null" }
                            return@withContext MaintenanceModeSetting(enabled = enabled, message = message)
                        } catch (_: Exception) {
                            val enabled = valueStr.equals("true", ignoreCase = true)
                            return@withContext MaintenanceModeSetting(enabled = enabled)
                        }
                    }
                }
            } else {
                Log.d("SupabaseRepo", "getAppSetting response code: ${response.code()}")
            }
        } catch (e: Exception) {
            Log.e("SupabaseRepo", "Error checking maintenance mode: ${e.message}")
        }
        null
    }

    companion object {
        const val MIN_PAYOUT_AMOUNT = 100.0
        private val TERMINAL_STATUSES = setOf("delivered", "cancelled", "rejected")
        private val OPEN_ASSIGNMENT_STATUSES = setOf("assigned", "accepted", "arrived_pickup", "picked_up", "out_for_delivery", "arrived_drop")
        // Offers stay open 60-120 s and FCM rings at once, so a 30 s safety-net poll still catches a missed push.
        private const val POLL_INTERVAL_MS = 30_000L
        private const val CASH_LEDGER_LIMIT = 1000

        @Volatile
        private var INSTANCE: SupabaseRepository? = null

        fun getInstance(context: Context): SupabaseRepository {
            return INSTANCE ?: synchronized(this) {
                val appCtx = context.applicationContext
                val prefs = AppPreferences(appCtx)
                INSTANCE ?: SupabaseRepository(appCtx, prefs).also { INSTANCE = it }
            }
        }
    }
}
