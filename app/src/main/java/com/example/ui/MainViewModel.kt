package com.example.ui

import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import android.app.NotificationChannel
import android.media.AudioAttributes
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.data.local.AppPreferences
import com.example.data.location.LocationTracker
import com.example.data.model.*
import com.example.data.remote.SupabaseRepository
import com.example.service.OrderAlert
import com.example.service.OrderAlertNotifier
import com.example.service.SndmartFirebaseMessagingService
import com.example.util.availableForPayout
import com.example.util.UpdateDecision
import com.example.util.cashInHand
import com.example.util.decideUpdate
import com.example.util.pendingHandover
import com.example.util.todayEarnings
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AuthUiState {
    object Unauthenticated : AuthUiState
    object Loading : AuthUiState
    object OnboardingRequired : AuthUiState
    data class UnderReview(val partner: DeliveryPartner) : AuthUiState
    data class Rejected(val partner: DeliveryPartner, val reason: String) : AuthUiState
    data class Authenticated(val partner: DeliveryPartner) : AuthUiState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val prefs = AppPreferences(application)
    val repository = SupabaseRepository.getInstance(application)
    val locationTracker = LocationTracker.getInstance(application)

    private val _authUiState = MutableStateFlow<AuthUiState>(AuthUiState.Loading)
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    private val _fcmTokenState = MutableStateFlow(prefs.fcmDeviceToken)
    val fcmTokenState: StateFlow<String> = _fcmTokenState.asStateFlow()

    private val _isFcmOnline = MutableStateFlow(prefs.isFcmRegistered)
    val isFcmOnline: StateFlow<Boolean> = _isFcmOnline.asStateFlow()

    val currentPartner = repository.currentPartner

    // ---------- Quick Helper (its own tab: requests, running work, history) ----------
    data class HelperUi(
        val loaded: Boolean = false,
        val enabled: Boolean = false,
        val hasBookings: Boolean = false,
        val requests: List<HelperJob> = emptyList(),
        val bookings: List<HelperJob> = emptyList(),
        val summary: HelperSummaryDto? = null,
        val rating: Double? = null,
        val ratings: Int = 0
    ) {
        /** The Helper tab shows for helpers, and for anyone who still has helper bookings. */
        val showTab get() = enabled || hasBookings
        val active get() = bookings.filter { it.status in setOf("accepted", "on_the_way", "started") }
        val toCollect get() = bookings.filter { it.status == "completed" && !it.paymentCollected }
        /** What the tab badge counts: requests waiting for an answer, a running job, an extra-time request. */
        val badge get() = (if (active.isEmpty()) requests.size else 0) + active.size + active.count { it.pendingExtension != null } + toCollect.size
    }

    private val _helperUi = MutableStateFlow(HelperUi())
    val helperUi: StateFlow<HelperUi> = _helperUi.asStateFlow()
    private var helperJob: kotlinx.coroutines.Job? = null
    private val ringedHelperIds = mutableSetOf<String>()

    /** Counter the screen listens to: every change asks it to open the Helper tab. */
    private val _openHelperTab = MutableStateFlow(0)
    val openHelperTab: StateFlow<Int> = _openHelperTab.asStateFlow()
    fun openHelperTab() { _openHelperTab.value += 1 }

    /** A push asked to open a screen ("incentives" or "earnings"); the screen that handles it clears it. */
    private val _openScreen = MutableStateFlow<String?>(null)
    val openScreen: StateFlow<String?> = _openScreen.asStateFlow()
    fun requestOpenScreen(name: String) { _openScreen.value = name }
    fun clearOpenScreen() { _openScreen.value = null }

    /**
     * Looks at helper requests and bookings now and then: every 20 s on screen, 45 s in the
     * background (pushes ring at once; this catches a missed one). A partner who is not a
     * helper and has no bookings is checked every 3 minutes.
     */
    fun startHelperWatcher() {
        helperJob?.cancel()
        helperJob = viewModelScope.launch {
            while (true) {
                refreshHelperNow()
                val ui = _helperUi.value
                delay(
                    when {
                        ui.loaded && !ui.enabled && !ui.hasBookings -> 3 * 60_000L
                        com.example.MainActivity.isVisible -> 20_000L
                        else -> 45_000L
                    }
                )
            }
        }
    }

    /** Refreshes the remote control data (banners, flags) for this partner's city. */
    suspend fun refreshRemoteConfig(context: android.content.Context) {
        val cityId = (_authUiState.value as? AuthUiState.Authenticated)?.partner?.cityId
        com.example.remote.RemoteConfigStore.refresh(context, minGapMs = 30 * 60_000L) { repository.getRemoteConfigRaw(cityId, com.example.BuildConfig.VERSION_CODE) }
    }

    private val _incentive = MutableStateFlow<IncentiveStatus?>(null)
    val incentive: StateFlow<IncentiveStatus?> = _incentive.asStateFlow()
    fun refreshIncentive() { viewModelScope.launch { repository.getIncentiveStatus().onSuccess { _incentive.value = it.takeIf { s -> s.enabled } } } }

    // ---------------------------------------------------------------- deposit, COD limit, photo rule, slots
    /** Null until loaded, or when the server does not have these features yet (old behaviour then). */
    val workStatus: StateFlow<WorkStatus?> = repository.workStatus
    fun refreshWorkStatus() { viewModelScope.launch { repository.fetchWorkStatus() } }

    /** False only when the city switched proof photos off; unknown = still ask for photos. */
    val proofPhotosRequired: StateFlow<Boolean> = repository.workStatus
        .map { it?.requireProofPhotos != false }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _shiftBoard = MutableStateFlow<ShiftBoard?>(null)
    val shiftBoard: StateFlow<ShiftBoard?> = _shiftBoard.asStateFlow()
    private val _shiftBoardError = MutableStateFlow<String?>(null)
    val shiftBoardError: StateFlow<String?> = _shiftBoardError.asStateFlow()
    private val _shiftBusy = MutableStateFlow<String?>(null)
    /** Slot / booking id being booked or cancelled right now (its button shows a spinner). */
    val shiftBusy: StateFlow<String?> = _shiftBusy.asStateFlow()

    fun refreshShiftBoard() {
        viewModelScope.launch {
            repository.getShiftBoard()
                .onSuccess { _shiftBoard.value = it; _shiftBoardError.value = null }
                .onFailure { _shiftBoardError.value = it.message ?: "Could not load slots" }
        }
    }

    fun bookShift(offer: ShiftOffer) {
        if (_shiftBusy.value != null) return
        viewModelScope.launch {
            _shiftBusy.value = offer.slotId + offer.date
            val res = repository.bookShift(offer.slotId, offer.date)
            res.onSuccess {
                com.example.util.AppFeedback.confirm()
                showMessage("Booked: ${offer.name}, ${com.example.util.SlotFormat.dayLabel(offer.date)} ${com.example.util.SlotFormat.time12(offer.startTime)}. Be online on time.")
            }.onFailure { showMessage(it.message ?: "Could not book this slot") }
            repository.getShiftBoard().onSuccess { _shiftBoard.value = it }
            repository.fetchWorkStatus()
            _shiftBusy.value = null
        }
    }

    fun cancelShift(booking: ShiftBooking) {
        if (_shiftBusy.value != null) return
        viewModelScope.launch {
            _shiftBusy.value = booking.id
            val res = repository.cancelShift(booking.id)
            res.onSuccess { status ->
                showMessage(
                    if (status == "late_cancelled" && booking.penaltyAmount > 0) "Slot cancelled. Penalty ₹${com.example.util.SlotFormat.rupees(booking.penaltyAmount)} was cut from your wallet."
                    else "Slot cancelled. No penalty."
                )
            }.onFailure { showMessage(it.message ?: "Could not cancel this slot") }
            repository.getShiftBoard().onSuccess { _shiftBoard.value = it }
            repository.fetchWorkStatus()
            if (res.isSuccess) repository.fetchEarnings()
            _shiftBusy.value = null
        }
    }

    /** Starts the online UPI payment of the security deposit; [open] shows Razorpay Checkout. */
    fun payDeposit(open: (CashPayOrder, String?) -> Unit) {
        if (_isActionLoading.value) return
        viewModelScope.launch {
            _isActionLoading.value = true
            // No amount: the server takes the deposit amount of the city (partner_cash_pay_prepare).
            val res = repository.createCashPayment(null)
            _isActionLoading.value = false
            res.onSuccess {
                pendingCashPaymentId = it.paymentId
                open(it, prefs.userPhone)
            }.onFailure { showMessage(it.message ?: "Could not start the payment") }
        }
    }

    /** Invitation to join as helper: null = nothing to show; else the request status ("none" = never asked). */
    private val _helperInvite = MutableStateFlow<String?>(null)
    val helperInvite: StateFlow<String?> = _helperInvite.asStateFlow()
    fun refreshHelperInvite() {
        viewModelScope.launch {
            val r = repository.getHelperJoinInfo().getOrNull() ?: return@launch
            val (cityOn, isHelper, status) = r
            _helperInvite.value = if (cityOn && !isHelper) (status ?: "none") else null
        }
    }
    fun requestHelperJoin() {
        viewModelScope.launch {
            repository.requestHelperJoin()
                .onSuccess { showMessage("Request sent / ವಿನಂತಿ ಕಳುಹಿಸಲಾಗಿದೆ"); refreshHelperInvite() }
                .onFailure { showMessage(it.message ?: "Could not send the request") }
        }
    }

    fun refreshHelper() { viewModelScope.launch { refreshHelperNow(); refreshHelperInvite() } }

    private suspend fun refreshHelperNow() {
        val status = repository.getHelperStatus().getOrNull() ?: return
        if (!status.enabled && !status.hasBookings) {
            _helperUi.value = HelperUi(loaded = true)
            return
        }
        val requests = if (status.enabled) repository.getHelperRequests().getOrNull() else emptyList()
        val bookings = repository.getHelperBookings().getOrNull()
        val summary = repository.getHelperSummary().getOrNull()
        val prev = _helperUi.value
        _helperUi.value = HelperUi(
            loaded = true, enabled = status.enabled, hasBookings = status.hasBookings,
            requests = requests ?: prev.requests, bookings = bookings ?: prev.bookings, summary = summary ?: prev.summary,
            rating = status.avgRating, ratings = status.totalRatings
        )
        val ui = _helperUi.value
        // A request taken by someone else, cancelled or expired stops ringing here too.
        val openIds = ui.requests.map { it.id }.toSet()
        ringedHelperIds.filter { it !in openIds }.forEach { OrderAlertNotifier.cancel(getApplication(), it) }
        ringedHelperIds.retainAll(openIds)
        // A request the push missed (or arrived while the app was open) rings like a new order.
        // Only a fresh one, only for a partner who is online and not busy with another booking.
        val online = (_authUiState.value as? AuthUiState.Authenticated)?.partner?.isOnline == true
        if (status.enabled && online && ui.active.isEmpty()) {
            val now = System.currentTimeMillis()
            ui.requests.forEach { job ->
                val age = com.example.util.parseIsoMillis(job.createdAt)?.let { now - it } ?: Long.MAX_VALUE
                if (job.id !in ringedHelperIds && age < 2 * 60_000L) {
                    ringedHelperIds += job.id
                    OrderAlertNotifier.show(
                        getApplication(),
                        OrderAlert(
                            assignmentId = job.id, title = "New Helper Request",
                            body = job.taskDescription, storeName = "${job.taskType} · ${job.durationMinutes} min",
                            customerAddress = job.addressLine, paymentMode = job.paymentMethod,
                            totalAmount = job.helperAmount.toInt().toString(), expiresAtIso = null, kind = OrderAlert.KIND_HELPER
                        )
                    )
                }
            }
        }
    }

    /** Accepts a helper request from the notification, then opens the Helper tab. */
    fun acceptHelper(bookingId: String) {
        viewModelScope.launch {
            repository.acceptHelperRequest(bookingId)
                .onSuccess { OrderAlertNotifier.cancel(getApplication(), bookingId); showMessage("Booking accepted. Go to the customer."); openHelperTab() }
                .onFailure { OrderAlertNotifier.cancel(getApplication(), bookingId); showMessage(it.message ?: "Could not accept") }
            refreshHelperNow()
        }
    }
    val assignments = repository.assignments
    val incomingAssignmentAlert = repository.incomingAssignmentAlert
    val earnings = repository.earnings
    val cashLedger = repository.cashLedger

    /** COD cash status from the server; [CashStatus.mustSettle] locks the app on the settlement screen. */
    val cashStatus = repository.cashStatus
    val paymentRequests = repository.paymentRequests
    val bankDetails = repository.bankDetails
    val notifications = repository.notifications
    val reviews = repository.reviews
    val currentLocation = locationTracker.currentLocation
    val isTrackingLocation = locationTracker.isTracking

    private val _selectedAssignmentForDetail = MutableStateFlow<DeliveryAssignment?>(null)
    val selectedAssignmentForDetail: StateFlow<DeliveryAssignment?> = _selectedAssignmentForDetail.asStateFlow()

    private val _pickupPhotoUploadState = MutableStateFlow<UploadState>(UploadState.Idle)
    val pickupPhotoUploadState: StateFlow<UploadState> = _pickupPhotoUploadState.asStateFlow()

    private val _dropPhotoUploadState = MutableStateFlow<UploadState>(UploadState.Idle)
    val dropPhotoUploadState: StateFlow<UploadState> = _dropPhotoUploadState.asStateFlow()

    fun resetPickupPhotoUploadState(existingUrl: String? = null) {
        if (!existingUrl.isNullOrBlank()) {
            _pickupPhotoUploadState.value = UploadState.Success(existingUrl)
        } else {
            _pickupPhotoUploadState.value = UploadState.Idle
        }
    }

    fun resetDropPhotoUploadState(existingUrl: String? = null) {
        if (!existingUrl.isNullOrBlank()) {
            _dropPhotoUploadState.value = UploadState.Success(existingUrl)
        } else {
            _dropPhotoUploadState.value = UploadState.Idle
        }
    }

    private val _isActionLoading = MutableStateFlow(false)
    val isActionLoading: StateFlow<Boolean> = _isActionLoading.asStateFlow()

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage.asStateFlow()

    val dataFetchError = repository.dataFetchError
    val isDataLoading = repository.isDataLoading
    val canLoadMoreDeliveries = repository.canLoadMoreAssignments
    val isLoadingMoreDeliveries = repository.isLoadingMoreAssignments

    val activeAssignments = assignments.map { list ->
        list.filter { it.status in listOf("accepted", "arrived_pickup", "picked_up", "out_for_delivery", "arrived_drop") }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** (today's net earnings, today's deliveries, today's pending earnings) */
    val todayEarningsSummary = earnings.map { list ->
        val summary = todayEarnings(list)
        Triple(summary.total, summary.deliveries, summary.pending)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Triple(0.0, 0, 0))

    val availablePayoutBalance = combine(earnings, paymentRequests) { e, r -> availableForPayout(e, r) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    val cashInHandBalance = cashLedger.map { cashInHand(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    val pendingHandoverBalance = cashLedger.map { pendingHandover(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    companion object {
        const val CURRENT_APP_VERSION = BuildConfig.VERSION_NAME
        // Location goes up every 6 min; the server stops offering orders after 15 min without one.
        private const val LOCATION_STALE_AFTER_MS = 13 * 60 * 1000L

        fun compareVersions(a: String, b: String): Int = com.example.util.compareVersions(a, b)
    }

    private val _isCheckingStartup = MutableStateFlow(true)
    val isCheckingStartup: StateFlow<Boolean> = _isCheckingStartup.asStateFlow()

    private val _blockingUpdateInfo = MutableStateFlow<AppVersionInfo?>(null)
    val blockingUpdateInfo: StateFlow<AppVersionInfo?> = _blockingUpdateInfo.asStateFlow()

    private val _isUpdateRequired = MutableStateFlow(false)
    val isUpdateRequired: StateFlow<Boolean> = _isUpdateRequired.asStateFlow()

    /**
     * The server set this partner offline (location stopped updating for 30 min) while the
     * partner had chosen to be online. Shows "You were set offline..." with a Go online button.
     */
    private val _autoOfflineNotice = MutableStateFlow(false)
    val autoOfflineNotice: StateFlow<Boolean> = _autoOfflineNotice.asStateFlow()

    fun dismissAutoOfflineNotice() {
        prefs.onlineIntent = false
        _autoOfflineNotice.value = false
    }

    @Volatile
    private var changingOnline = false

    /**
     * Non-null while online and the server has not accepted a location for 13 minutes; the
     * value says why, for the "Location is not updating" banner. The server only offers
     * orders to partners whose location is under 15 minutes old.
     */
    val locationNotUpdating: StateFlow<LocationTracker.Problem?> = combine(
        locationTracker.isTracking,
        locationTracker.lastPushOkElapsed,
        locationTracker.problem,
        flow { while (true) { emit(Unit); delay(15_000L) } }
    ) { tracking, lastOk, problem, _ ->
        if (!tracking) return@combine null
        val since = maxOf(lastOk, locationTracker.trackingStartedElapsed)
        val stale = android.os.SystemClock.elapsedRealtime() - since > LOCATION_STALE_AFTER_MS
        if (stale) (if (problem == LocationTracker.Problem.NONE) LocationTracker.Problem.NO_FIX else problem) else null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * Keeps the UI and tracking in line with the server row: "Online" is shown only when the
     * server says so. Runs for every server read of the partner (startup, resume, polling).
     */
    private fun reconcileWithServer(partner: DeliveryPartner) {
        val current = _authUiState.value as? AuthUiState.Authenticated ?: return
        if (changingOnline) return
        if (partner.isOnline) {
            _autoOfflineNotice.value = false
            if (!locationTracker.isTracking.value && locationTracker.hasLocationPermission()) {
                locationTracker.startTracking()
            }
        } else {
            if (locationTracker.isTracking.value) locationTracker.stopTracking()
            if (prefs.onlineIntent && repository.cashStatus.value?.blocked != true) _autoOfflineNotice.value = true
        }
        if (current.partner.isOnline != partner.isOnline || current.partner.isAvailable != partner.isAvailable) {
            _authUiState.value = AuthUiState.Authenticated(
                current.partner.copy(isOnline = partner.isOnline, isAvailable = partner.isAvailable)
            )
        }
    }

    /** Set when a newer build exists but is not mandatory; the partner can choose "Later". */
    private val _optionalUpdateInfo = MutableStateFlow<AppVersionInfo?>(null)
    val optionalUpdateInfo: StateFlow<AppVersionInfo?> = _optionalUpdateInfo.asStateFlow()
    private var dismissedOptionalVersion: String? = null

    fun dismissOptionalUpdate() {
        dismissedOptionalVersion = _optionalUpdateInfo.value?.latestVersion
        _optionalUpdateInfo.value = null
    }

    private val _maintenanceModeActive = MutableStateFlow(false)
    val maintenanceModeActive: StateFlow<Boolean> = _maintenanceModeActive.asStateFlow()

    private val _maintenanceMessage = MutableStateFlow<String?>(null)
    val maintenanceMessage: StateFlow<String?> = _maintenanceMessage.asStateFlow()

    private val _cities = MutableStateFlow<List<City>>(emptyList())
    val cities: StateFlow<List<City>> = _cities.asStateFlow()

    init {
        repository.onSessionExpired = { reason ->
            viewModelScope.launch { endSession(reason) }
        }
        runStartupChecks()
        checkInitialSession()
        loadCities()
        viewModelScope.launch {
            repository.currentPartner.filterNotNull().collect { reconcileWithServer(it) }
        }
        viewModelScope.launch {
            // Set offline for the cash limit, not for stale location: no "Go online" notice.
            repository.cashStatus.filterNotNull().collect { status ->
                if (status.blocked) {
                    prefs.onlineIntent = false
                    _autoOfflineNotice.value = false
                }
            }
        }
    }

    fun refreshCashStatus() {
        viewModelScope.launch { repository.fetchCashStatus() }
    }

    private var pendingCashPaymentId: String? = null

    /** Starts the online UPI payment of the cash in hand, or of [amount] (a custom part of it); [open] shows Razorpay Checkout. */
    fun payCashOnline(amount: Double? = null, open: (CashPayOrder, String?) -> Unit) {
        if (_isActionLoading.value) return
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.createCashPayment(amount)
            _isActionLoading.value = false
            res.onSuccess {
                pendingCashPaymentId = it.paymentId
                open(it, prefs.userPhone)
            }.onFailure { showMessage(it.message ?: "Could not start the payment") }
        }
    }

    /** Razorpay finished: the server verifies the payment itself (signature / Razorpay lookup), then the app opens. */
    fun onCashPaymentResult(orderId: String?, paymentId: String?, signature: String?, failed: Boolean) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val params = mutableMapOf("action" to if (failed || signature.isNullOrBlank()) "sync" else "verify")
            pendingCashPaymentId?.let { params["payment_id"] = it }
            if (params["action"] == "verify") {
                params["razorpay_order_id"] = orderId.orEmpty()
                params["razorpay_payment_id"] = paymentId.orEmpty()
                params["razorpay_signature"] = signature.orEmpty()
            }
            val res = repository.confirmCashPayment(params)
            _isActionLoading.value = false
            res.onSuccess {
                when (it) {
                    "paid", "already_paid" -> { pendingCashPaymentId = null; showMessage("Payment received.") }
                    else -> if (!failed) showMessage("Payment is being confirmed. The app opens automatically in a minute.")
                }
            }.onFailure { showMessage(it.message ?: "Payment could not be confirmed yet. It will be checked again automatically.") }
        }
    }

    fun submitCashSettlement(utr: String, amount: Double? = null, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.submitCashSettlement(utr, amount)
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Settlement submitted. The app opens once your city admin verifies it.")
            }.onFailure {
                showMessage(it.message ?: "Could not submit settlement")
            }
            onDone(res.isSuccess)
        }
    }

    fun runStartupChecks() {
        viewModelScope.launch {
            _isCheckingStartup.value = true
            try {
                // A failed check (offline) keeps the previous decision instead of unblocking.
                val versionInfo = repository.checkAppVersion()
                if (versionInfo != null) {
                    val decision = decideUpdate(
                        installedVersion = CURRENT_APP_VERSION,
                        minimumSupportedVersion = versionInfo.minimumSupportedVersion,
                        latestVersion = versionInfo.latestVersion,
                        forceUpdate = versionInfo.forceUpdate
                    )
                    _blockingUpdateInfo.value = versionInfo.takeIf { decision == UpdateDecision.REQUIRED }
                    _isUpdateRequired.value = decision == UpdateDecision.REQUIRED
                    _optionalUpdateInfo.value = versionInfo.takeIf {
                        decision == UpdateDecision.OPTIONAL && it.latestVersion != dismissedOptionalVersion
                    }
                    if (decision == UpdateDecision.REQUIRED) return@launch
                }

                val settings = repository.checkMaintenanceMode()
                if (settings != null && settings.enabled) {
                    _maintenanceModeActive.value = true
                    _maintenanceMessage.value = settings.message
                        ?: "New orders are temporarily paused platform-wide. You can still complete any deliveries already assigned to you."
                } else {
                    _maintenanceModeActive.value = false
                    _maintenanceMessage.value = null
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error during runStartupChecks: ${e.message}")
            } finally {
                _isCheckingStartup.value = false
            }
        }
    }

    fun loadCities(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val list = repository.fetchCities(forceRefresh = forceRefresh)
            _cities.value = list
        }
    }

    private fun checkInitialSession() {
        viewModelScope.launch {
            val token = prefs.token
            val refreshToken = prefs.refreshToken
            val userId = prefs.userId
            if ((!token.isNullOrBlank() || !refreshToken.isNullOrBlank()) && !userId.isNullOrBlank()) {
                // Fast start: a rider who was approved last time sees the dashboard from the saved profile at once.
                // Nothing starts from this (no tracking, no alerts); the real profile follows a moment later and does the usual set-up.
                val savedId = prefs.currentPartnerId
                if (!savedId.isNullOrBlank() && prefs.approvalStatus.equals("approved", ignoreCase = true) && _authUiState.value !is AuthUiState.Authenticated) {
                    _authUiState.value = AuthUiState.Authenticated(
                        DeliveryPartner(
                            id = savedId, userId = userId, name = prefs.partnerName, vehicleType = prefs.partnerVehicleType,
                            vehicleNumber = prefs.partnerVehicleNumber, approvalStatus = "approved",
                            isOnline = prefs.onlineState, isAvailable = prefs.availableState
                        )
                    )
                    // Do not wait for the profile check: the first screen's data is already on its way (and the saved copy is on screen).
                    if (!prefs.token.isNullOrBlank()) loadAllBackendData()
                }
                val sessionValid = repository.ensureValidSession().isSuccess
                if (!sessionValid) {
                    endSession("Your session expired, please log in again")
                    return@launch
                }
                val partner = repository.checkPartnerProfile(userId, prefs.userEmail ?: "", prefs.userPhone ?: "")
                if (partner == null) {
                    openRegistration()
                } else {
                    updateAuthStateForPartner(partner)
                }
            } else {
                _authUiState.value = AuthUiState.Unauthenticated
            }
        }
    }

    fun onAppResume() {
        // Picks up a force update the admin enabled while the app was in the background.
        runStartupChecks()
        viewModelScope.launch {
            if (_authUiState.value is AuthUiState.Authenticated || _authUiState.value is AuthUiState.UnderReview) {
                val sessionValid = repository.ensureValidSession().isSuccess
                if (!sessionValid) {
                    endSession("Your session expired, please log in again")
                } else {
                    // Read the own row first: the server may have set us offline meanwhile.
                    repository.fetchOwnPartnerRow()
                    repository.fetchAllBackendData()
                }
            }
        }
    }

    private fun updateAuthStateForPartner(partner: DeliveryPartner) {
        fetchAndRegisterFcmToken(showToast = false)
        when (partner.approvalStatus.lowercase()) {
            "pending" -> {
                _authUiState.value = AuthUiState.UnderReview(partner)
                loadAllBackendData()
            }
            "rejected" -> {
                _authUiState.value = AuthUiState.Rejected(partner, partner.rejectionReason ?: "Application could not be approved at this time.")
            }
            else -> {
                _authUiState.value = AuthUiState.Authenticated(partner)
                if (partner.isOnline) {
                    if (locationTracker.hasLocationPermission()) {
                        locationTracker.startTracking()
                    } else {
                        // Online on the server but we cannot share location: go offline so
                        // dispatch does not assign orders to a partner it cannot see.
                        toggleOffline()
                    }
                }
                repository.startRealtimeWatcher()
                loadAllBackendData()
                startHelperWatcher()
            }
        }
    }

    fun loadAllBackendData() {
        viewModelScope.launch {
            repository.fetchAllBackendData()
        }
    }

    fun refreshDeliveries() {
        viewModelScope.launch {
            _isActionLoading.value = true
            repository.fetchAssignments(page = 0)
            _isActionLoading.value = false
            showMessage("Deliveries refreshed from server")
        }
    }

    fun loadMoreDeliveries() {
        viewModelScope.launch {
            repository.loadMoreAssignments()
        }
    }

    fun refreshAllData() {
        viewModelScope.launch {
            _isActionLoading.value = true
            runStartupChecks()
            repository.fetchAllBackendData()
            _isActionLoading.value = false
            showMessage("All data refreshed from server")
        }
    }

    /** Login or registration, step 1: a 6-digit code to the number. The result is a message in plain words, or null when it was sent. */
    fun sendLoginCode(phone: String, onResult: (String?) -> Unit) {
        viewModelScope.launch { onResult(repository.sendLoginCode(phone).exceptionOrNull()?.message) }
    }

    /** Step 2: the code is right, so the dashboard, the status of the application or the saved form opens. */
    fun loginWithCode(phone: String, code: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            repository.loginWithCode(phone, code)
                .onSuccess { partner -> if (partner == null) openRegistration() else updateAuthStateForPartner(partner); onResult(null) }
                .onFailure { onResult(it.message ?: "That did not work. Please try again.") }
        }
    }

    // ---------------------------------------------------------------- registration: saved on the server while the partner types
    private val _registration = MutableStateFlow(RegistrationUi())
    val registration: StateFlow<RegistrationUi> = _registration.asStateFlow()
    var registrationForm by mutableStateOf(RegistrationForm())
        private set
    var registrationStep by mutableIntStateOf(1)
        private set
    private var correcting = false
    private var registrationSaveJob: Job? = null
    private val registrationSaving = Mutex()
    private var registrationDirty = false

    private fun openRegistration(correct: Boolean = false) {
        correcting = correct
        registrationDirty = false
        _registration.value = RegistrationUi()
        _authUiState.value = AuthUiState.OnboardingRequired
        loadRegistration()
    }

    /** Opens the application of this number where it stopped; a new number starts one. */
    fun loadRegistration() {
        viewModelScope.launch {
            _registration.value = RegistrationUi()
            if (_cities.value.isEmpty()) loadCities(forceRefresh = true)
            val opened = repository.registrationGet(start = false).mapCatching { i ->
                if (i.status == "none") repository.registrationGet(start = true).getOrThrow().copy(otherLogin = i.otherLogin) else i
            }
            val info = opened.getOrElse { e -> _registration.value = RegistrationUi(loading = false, loadError = e.message); return@launch }
            if (info.status == "approved" || (info.status != "draft" && !correcting)) {
                val partner = repository.checkPartnerProfile(prefs.userId.orEmpty(), "", prefs.userPhone.orEmpty())
                if (partner != null) updateAuthStateForPartner(partner)
                else _registration.value = RegistrationUi(loading = false, loadError = "Could not open your account. Please try again.")
                return@launch
            }
            val f = info.form
            registrationForm = f
            registrationStep = if (info.status == "draft") info.step else 1
            _registration.value = RegistrationUi(
                loading = false, status = info.status, reason = info.reason, phone = info.phone, otherLogin = info.otherLogin,
                resumed = info.status == "draft" && (info.step > 1 || f.vehicleType != null || f.aadhaarPath != null)
            )
        }
    }

    /** "Correct and send again" on an application that is waiting or was sent back. */
    fun retryOnboarding() = openRegistration(correct = true)

    fun changeRegistration(change: (RegistrationForm) -> RegistrationForm) {
        val next = change(registrationForm)
        if (next == registrationForm) return
        registrationForm = next
        registrationDirty = true
        _registration.update { it.copy(error = null) }
        registrationSaveJob?.cancel()
        registrationSaveJob = viewModelScope.launch { delay(900); launch { saveRegistrationNow() } }
    }

    fun goToRegistrationStep(step: Int) {
        val to = step.coerceIn(1, RegistrationForm.STEPS)
        if (to == registrationStep) return
        registrationStep = to
        registrationDirty = true
        _registration.update { it.copy(error = null) }
        saveRegistration()
    }

    fun saveRegistration() { viewModelScope.launch { saveRegistrationNow() } }

    /** One save at a time, always with the newest answers. An application that was already sent is only changed by sending it again. */
    private suspend fun saveRegistrationNow() {
        if (_registration.value.loading || _registration.value.status != "draft") return
        registrationSaving.withLock {
            if (!registrationDirty) return
            registrationDirty = false
            _registration.update { it.copy(save = "saving") }
            val ok = repository.registrationSave(registrationStep, registrationForm).isSuccess
            if (!ok) registrationDirty = true
            _registration.update { it.copy(save = if (ok) "saved" else "failed") }
        }
    }

    fun uploadRegistrationPhoto(aadhaar: Boolean, uri: android.net.Uri) {
        viewModelScope.launch {
            _registration.update { if (aadhaar) it.copy(uploadingAadhaar = true, aadhaarError = null, error = null) else it.copy(uploadingLicence = true, licenceError = null, error = null) }
            // a smaller JPEG: picked photos can be 10 MB and more, or a format the admin's browser cannot open
            val bytes = withContext(Dispatchers.IO) { com.example.util.ImageUtils.compressAndResizeUri(getApplication(), uri, maxDimension = 2000) }
            var problem: String? = null
            if (bytes == null || bytes.isEmpty()) problem = "This photo could not be opened. Please choose another one."
            else repository.uploadKycDocument(if (aadhaar) "aadhar" else "license", bytes)
                .onSuccess { path -> changeRegistration { if (aadhaar) it.copy(aadhaarPath = path) else it.copy(licencePath = path) }; saveRegistrationNow() }
                .onFailure { Log.e("MainViewModel", "Document upload: ${it.message}"); problem = "The photo did not upload. Check the internet and try again." }
            _registration.update { if (aadhaar) it.copy(uploadingAadhaar = false, aadhaarError = problem) else it.copy(uploadingLicence = false, licenceError = problem) }
        }
    }

    fun submitRegistration() {
        if (_registration.value.submitting) return
        registrationSaveJob?.cancel()
        viewModelScope.launch {
            _registration.update { it.copy(submitting = true, error = null) }
            val r = repository.registrationSubmit(registrationForm)
            if (r.isFailure) {
                _registration.update { it.copy(submitting = false, error = r.exceptionOrNull()?.message ?: "Could not send the application. Please try again.") }
                return@launch
            }
            registrationDirty = false
            correcting = false
            val partner = repository.checkPartnerProfile(prefs.userId.orEmpty(), "", prefs.userPhone.orEmpty())
            if (partner != null) updateAuthStateForPartner(partner) else loadRegistration()
        }
    }

    /** "Save and finish later": the answers stay on the server; the next login with this number opens them again. */
    fun leaveRegistration() {
        viewModelScope.launch {
            if (_registration.value.status != "draft") { correcting = false; loadRegistration(); return@launch }
            withTimeoutOrNull(8_000L) { saveRegistrationNow() }
            repository.deactivateDeviceToken()
            endSession("Saved. Log in with the same number to go on.")
        }
    }

    fun signInWithPhone(phone: String, password: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.signInWithPhonePassword(phone.trim(), password)
            _isActionLoading.value = false
            res.onSuccess { partner ->
                if (partner == null) {
                    openRegistration()
                } else {
                    updateAuthStateForPartner(partner)
                    showMessage("Welcome back, ${partner.name}!")
                }
            }.onFailure {
                showMessage(it.message ?: "Invalid mobile number or password.")
            }
        }
    }

    fun signUpWithEmail(email: String, password: String, onSent: (Boolean) -> Unit) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.signUpWithEmail(email.trim(), password)
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Verification code sent to $email")
                onSent(true)
            }.onFailure {
                showMessage(it.message ?: "Signup failed. Please try again.")
                onSent(false)
            }
        }
    }

    fun verifyEmailOtp(email: String, otp: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.verifyEmailOtp(email.trim(), otp.trim())
            _isActionLoading.value = false
            res.onSuccess { partner ->
                if (partner == null) {
                    openRegistration()
                    showMessage("Email verified! Please complete your partner KYC.")
                } else {
                    updateAuthStateForPartner(partner)
                    showMessage("Welcome back, ${partner.name}!")
                }
            }.onFailure {
                showMessage(it.message ?: "Invalid OTP. Please try again.")
            }
        }
    }

    fun signInWithEmail(email: String, password: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.signInWithEmailPassword(email.trim(), password)
            _isActionLoading.value = false
            res.onSuccess { partner ->
                if (partner == null) {
                    openRegistration()
                } else {
                    updateAuthStateForPartner(partner)
                    showMessage("Welcome back, ${partner.name}!")
                }
            }.onFailure {
                showMessage(it.message ?: "Invalid email or password.")
            }
        }
    }

    fun resendEmailOtp(email: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.resendEmailOtp(email.trim())
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Verification OTP resent to $email")
            }.onFailure {
                showMessage("Failed to resend OTP: ${it.message}")
            }
        }
    }

    fun forgotPassword(email: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.resetPasswordForEmail(email.trim())
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Password reset instructions sent to $email")
            }.onFailure {
                showMessage("Failed to request password reset: ${it.message}")
            }
        }
    }

    fun refreshApprovalStatus() {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.refreshApprovalStatus()
            _isActionLoading.value = false
            res.onSuccess { partner ->
                if (partner != null) {
                    updateAuthStateForPartner(partner)
                    if (partner.approvalStatus.equals("approved", ignoreCase = true)) {
                        showMessage("Account approved! Welcome to Sndmart.")
                    } else if (partner.approvalStatus.equals("rejected", ignoreCase = true)) {
                        showMessage("Account rejected: ${partner.rejectionReason ?: ""}")
                    } else {
                        showMessage("Status: Application still under review.")
                    }
                } else {
                    openRegistration()
                    showMessage("No application found on server. Please submit your KYC details.")
                }
            }.onFailure {
                showMessage("Could not refresh status: ${it.message}")
            }
        }
    }

    fun requestPasswordReset(phone: String, onSent: (Boolean) -> Unit) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.requestPasswordResetOtp(phone.trim())
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Reset code sent to ${repository.formatE164Phone(phone)}")
            }.onFailure {
                showMessage(it.message ?: "Could not send reset code")
            }
            onSent(res.isSuccess)
        }
    }

    fun resetPasswordWithOtp(phone: String, otp: String, newPassword: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.resetPasswordWithOtp(phone.trim(), otp.trim(), newPassword)
            _isActionLoading.value = false
            res.onSuccess { partner ->
                showMessage("Password updated. You are now signed in.")
                if (partner == null) openRegistration()
                else updateAuthStateForPartner(partner)
            }.onFailure {
                showMessage(it.message ?: "Could not reset password")
            }
            onDone(res.isSuccess)
        }
    }

    fun requestCashRemittance(amount: Double, note: String? = null) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.requestCashRemittance(amount, note)
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Cash handover of ₹${formatRupees(amount)} sent. Waiting for hub confirmation.")
            }.onFailure {
                showMessage(it.message ?: "Failed to submit remittance request")
            }
        }
    }

    fun goOnlineWithLocation() {
        viewModelScope.launch {
            changingOnline = true
            _isActionLoading.value = true
            // Dispatch assigns by distance, so a real GPS fix is required to go online.
            val fix = locationTracker.getCurrentGpsLocation()
            if (fix == null) {
                _isActionLoading.value = false
                changingOnline = false
                showMessage("Unable to get your GPS location. Turn on location services and try again.")
                return@launch
            }
            val (lat, lng) = fix
            val res = repository.setOnline(isOnline = true, lat = lat, lng = lng)
            _isActionLoading.value = false
            changingOnline = false
            res.onSuccess {
                prefs.onlineIntent = true
                _autoOfflineNotice.value = false
                val current = _authUiState.value
                if (current is AuthUiState.Authenticated) {
                    _authUiState.value = AuthUiState.Authenticated(
                        current.partner.copy(
                            isOnline = true,
                            isAvailable = true,
                            latitude = lat,
                            longitude = lng,
                            currentLat = lat,
                            currentLng = lng
                        )
                    )
                }
                locationTracker.startTracking()
                showMessage("You are now ONLINE. Live GPS location active.")
            }.onFailure { err ->
                showMessage(err.message ?: "Failed to go online")
            }
        }
    }

    fun toggleOffline() {
        viewModelScope.launch {
            changingOnline = true
            _isActionLoading.value = true
            locationTracker.stopTracking()
            prefs.onlineIntent = false
            _autoOfflineNotice.value = false
            val res = repository.setOnline(isOnline = false)
            _isActionLoading.value = false
            changingOnline = false
            res.onSuccess {
                val current = _authUiState.value
                if (current is AuthUiState.Authenticated) {
                    _authUiState.value = AuthUiState.Authenticated(current.partner.copy(isOnline = false))
                }
                showMessage("You are now OFFLINE")
            }.onFailure { err ->
                showMessage(err.message ?: "Failed to go offline")
            }
        }
    }

    fun onLocationPermissionDenied() {
        showMessage("Location access is required to receive delivery orders")
    }

    fun toggleOnline(online: Boolean) {
        if (online) {
            if (locationTracker.hasLocationPermission()) {
                goOnlineWithLocation()
            } else {
                onLocationPermissionDenied()
            }
        } else {
            toggleOffline()
        }
    }

    fun toggleAvailable(available: Boolean) {
        viewModelScope.launch {
            val res = repository.setAvailability(available)
            res.onSuccess {
                val current = _authUiState.value
                if (current is AuthUiState.Authenticated) {
                    _authUiState.value = AuthUiState.Authenticated(current.partner.copy(isAvailable = available))
                }
                showMessage(if (available) "Status: AVAILABLE for deliveries" else "Status: BUSY (Paused new orders)")
            }.onFailure {
                showMessage(it.message ?: "Could not change availability")
            }
        }
    }

    fun dismissIncomingAlert(assignmentId: String) {
        repository.dismissIncomingAlert(assignmentId)
    }

    fun acceptOrder(assignment: DeliveryAssignment) {
        OrderAlertNotifier.cancel(getApplication(), assignment.id)
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.respondToAssignment(
                assignmentId = assignment.id,
                accept = true,
                assignmentSnapshot = assignment
            )
            _isActionLoading.value = false
            res.onSuccess {
                // Immediately close the "New Order Alert" popup and navigate to the active delivery screen
                repository.dismissIncomingAlert(assignment.id)
                val accepted = assignments.value.find { it.id == assignment.id }
                    ?: assignment.copy(status = "accepted", acceptedAt = repository.currentIsoTimestamp())
                _selectedAssignmentForDetail.value = accepted
                showMessage("Order accepted! Navigating to active delivery.")
            }.onFailure { error ->
                Log.e("MainViewModel", "Accept order error: ${error.message}", error)
                showMessage(error.message ?: "Failed to accept order")
            }
        }
    }

    /** The offer card's countdown reached zero. Silent: no message for the partner. */
    fun onOfferTimeout(assignmentId: String) {
        viewModelScope.launch { repository.declineExpiredOffer(assignmentId) }
    }

    fun rejectOrder(assignmentId: String) {
        OrderAlertNotifier.cancel(getApplication(), assignmentId)
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.respondToAssignment(assignmentId, accept = false)
            _isActionLoading.value = false
            res.onSuccess {
                repository.dismissIncomingAlert(assignmentId)
                showMessage("Order declined")
            }.onFailure { error ->
                Log.e("MainViewModel", "Reject order error: ${error.message}", error)
                showMessage(error.message ?: "Failed to decline order")
            }
        }
    }

    fun respondToAssignment(assignmentId: String, accept: Boolean) {
        if (accept) {
            val target = assignments.value.find { it.id == assignmentId }
                ?: incomingAssignmentAlert.value?.takeIf { it.id == assignmentId }
                ?: DeliveryAssignment(id = assignmentId)
            acceptOrder(target)
        } else {
            rejectOrder(assignmentId)
        }
    }

    fun selectAssignmentById(assignmentId: String) {
        val found = assignments.value.find { it.id == assignmentId }
        if (found != null) {
            _selectedAssignmentForDetail.value = found
        } else {
            viewModelScope.launch {
                val fetched = repository.fetchAssignments()
                val target = fetched.find { it.id == assignmentId }
                if (target != null) {
                    _selectedAssignmentForDetail.value = target
                }
            }
        }
    }

    suspend fun fetchOrderItems(orderId: String): List<OrderItem> {
        return repository.fetchOrderItems(orderId)
    }

    // The QR of an order is made ahead of time (when the order screen opens) so "Show UPI QR" opens at once.
    private val qrCache = java.util.concurrent.ConcurrentHashMap<String, OrderQrResponse>()

    fun cachedOrderQr(orderId: String): OrderQrResponse? = qrCache[orderId]?.takeIf { !it.isPaid }

    /** Creates a door-step UPI QR so the customer can pay a COD order online (re-uses the one made ahead of time). */
    suspend fun createOrderQr(orderId: String): Result<OrderQrResponse> {
        cachedOrderQr(orderId)?.let { return Result.success(it) }
        return repository.createOrderQr(orderId).onSuccess { qrCache[orderId] = it }
    }

    /** Makes the QR in the background and downloads its picture, so nothing waits when the partner taps "Show UPI QR". */
    fun prefetchOrderQr(orderId: String) {
        if (orderId.isBlank() || cachedOrderQr(orderId) != null) return
        viewModelScope.launch {
            createOrderQr(orderId).onSuccess { qr ->
                qr.imageUrl?.let { url ->
                    val ctx = getApplication<Application>()
                    coil.Coil.imageLoader(ctx).enqueue(coil.request.ImageRequest.Builder(ctx).data(url).build())
                }
            }
        }
    }

    /** Polls whether the order's QR payment has arrived. */
    suspend fun checkOrderQrPaid(orderId: String): Result<Boolean> =
        repository.checkOrderQrPaid(orderId)

    // ONE QR for a whole multi-shop trip (made ahead of time like the single one; a QR lives 30 minutes, so an old one is not reused).
    private val groupQrCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, OrderQrResponse>>()

    fun cachedGroupQr(orderId: String): OrderQrResponse? =
        groupQrCache[orderId]?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000L && !it.second.isPaid }?.second

    suspend fun createGroupQr(orderId: String): Result<OrderQrResponse> {
        cachedGroupQr(orderId)?.let { return Result.success(it) }
        return repository.createGroupQr(orderId).onSuccess { groupQrCache[orderId] = System.currentTimeMillis() to it }
    }

    fun prefetchGroupQr(orderId: String) {
        if (orderId.isBlank() || cachedGroupQr(orderId) != null) return
        viewModelScope.launch {
            createGroupQr(orderId).onSuccess { qr ->
                qr.imageUrl?.let { url ->
                    val ctx = getApplication<Application>()
                    coil.Coil.imageLoader(ctx).enqueue(coil.request.ImageRequest.Builder(ctx).data(url).build())
                }
            }
        }
    }

    suspend fun checkGroupQrPaid(orderId: String): Result<Boolean> = repository.checkGroupQrPaid(orderId)

    /** "Send OTP": the same delivery code goes once to the customer's WhatsApp; [onDone] runs when the answer is in. */
    fun sendDeliveryOtp(assignmentId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val res = repository.sendDeliveryOtp(assignmentId)
            res.onSuccess { r ->
                showMessage(
                    when {
                        r.ok -> "OTP customer ke WhatsApp par bhej diya ✓ (customer ke app me bhi dikhta hai)"
                        r.reason == "template_pending" -> "WhatsApp OTP abhi chalu nahi hai. Customer ke app me OTP dikhta hai, unse maang lein."
                        r.reason == "no_whatsapp_number" -> "Customer ka WhatsApp number nahi mila. App wala OTP maang lein."
                        r.reason == "wait" -> "${r.seconds.coerceAtLeast(1)} second baad dobara bhejein."
                        r.reason == "limit" -> "OTP kai baar bheja ja chuka hai. Customer ke app me dekhne ko kahein."
                        r.reason == "not_ready" -> "Pehle pickup poora karein."
                        else -> "OTP nahi bhej paye. Customer ke app wala OTP maang lein."
                    }
                )
            }.onFailure { showMessage(it.message ?: "OTP nahi bhej paye. Dobara try karein.") }
            onDone()
        }
    }

    /** Warms up the login and the connection while the camera opens, so the proof photo uploads at once. */
    fun prewarmProofUpload() {
        viewModelScope.launch { repository.prewarmProofUpload() }
    }

    suspend fun uploadPickupPhoto(
        assignmentId: String,
        imageBytes: ByteArray
    ): Result<String> {
        _pickupPhotoUploadState.value = UploadState.Uploading
        _isActionLoading.value = true
        return try {
            val uploadRes = repository.uploadProofPhoto(assignmentId, "pickup", imageBytes)
            if (uploadRes.isFailure) {
                val err = uploadRes.exceptionOrNull()?.message ?: "Upload failed. Please try again."
                Log.e("MainViewModel", "Pickup photo upload failed: $err")
                _pickupPhotoUploadState.value = UploadState.Error(err)
                _isActionLoading.value = false
                showMessage("Upload failed: $err")
                Result.failure(Exception(err))
            } else {
                val photoPath = uploadRes.getOrThrow()
                // Saved to the assignment by the pickup RPC when the partner confirms pickup.
                repository.rememberPickupPhoto(assignmentId, photoPath)
                _isActionLoading.value = false
                _selectedAssignmentForDetail.update { it?.copy(pickupPhotoUrl = photoPath) }
                _pickupPhotoUploadState.value = UploadState.Success(photoPath)
                showMessage("Pickup photo uploaded successfully!")
                Result.success(photoPath)
            }
        } catch (e: Exception) {
            val err = e.message ?: "Upload failed. Please try again."
            Log.e("MainViewModel", "Pickup photo upload exception: $err", e)
            _pickupPhotoUploadState.value = UploadState.Error(err)
            _isActionLoading.value = false
            showMessage(err)
            Result.failure(e)
        }
    }

    fun uploadPickupPhoto(
        assignmentId: String,
        imageBytes: ByteArray,
        onSuccess: (String) -> Unit
    ) {
        viewModelScope.launch {
            val res = uploadPickupPhoto(assignmentId, imageBytes)
            res.onSuccess(onSuccess)
        }
    }

    suspend fun uploadDeliveredPhoto(
        assignmentId: String,
        imageBytes: ByteArray
    ): Result<String> {
        _dropPhotoUploadState.value = UploadState.Uploading
        _isActionLoading.value = true
        return try {
            val uploadRes = repository.uploadProofPhoto(assignmentId, "delivered", imageBytes)
            if (uploadRes.isFailure) {
                val err = uploadRes.exceptionOrNull()?.message ?: "Upload failed. Please try again."
                Log.e("MainViewModel", "Delivered photo upload failed: $err")
                _dropPhotoUploadState.value = UploadState.Error(err)
                _isActionLoading.value = false
                showMessage("Upload failed: $err")
                Result.failure(Exception(err))
            } else {
                val photoPath = uploadRes.getOrThrow()
                // Saved to the assignment by the deliver RPC together with the OTP check.
                repository.rememberDeliveredPhoto(assignmentId, photoPath)
                _isActionLoading.value = false
                _selectedAssignmentForDetail.update { it?.copy(deliveredPhotoUrl = photoPath) }
                _dropPhotoUploadState.value = UploadState.Success(photoPath)
                showMessage("Delivery proof photo uploaded successfully!")
                Result.success(photoPath)
            }
        } catch (e: Exception) {
            val err = e.message ?: "Upload failed. Please try again."
            Log.e("MainViewModel", "Delivered photo upload exception: $err", e)
            _dropPhotoUploadState.value = UploadState.Error(err)
            _isActionLoading.value = false
            showMessage(err)
            Result.failure(e)
        }
    }

    fun uploadDeliveredPhoto(
        assignmentId: String,
        imageBytes: ByteArray,
        onSuccess: (String) -> Unit
    ) {
        viewModelScope.launch {
            val res = uploadDeliveredPhoto(assignmentId, imageBytes)
            res.onSuccess(onSuccess)
        }
    }

    fun markPickedUp(assignmentId: String, photoUrl: String) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.markPickedUp(assignmentId, photoUrl)
            _isActionLoading.value = false
            res.onSuccess {
                _selectedAssignmentForDetail.update { it?.copy(status = "picked_up", pickupPhotoUrl = photoUrl.ifBlank { it.pickupPhotoUrl }) }
                // Multi-shop trip: open the NEXT shop's own pickup page straight away (one shop at a time, nothing combined).
                val cur = assignments.value.find { it.id == assignmentId } ?: _selectedAssignmentForDetail.value
                val loc = currentLocation.value
                val next = cur?.let { com.example.util.remainingPickups(it, assignments.value, loc.first, loc.second).firstOrNull() }
                if (next != null) {
                    _selectedAssignmentForDetail.value = next
                    showMessage("Pickup done ✓. Next shop: ${next.storeName}")
                } else {
                    showMessage("Order marked as Picked Up!")
                }
            }.onFailure { err ->
                Log.e("MainViewModel", "Confirm pickup error: ${err.message}", err)
                showMessage(err.message ?: "Failed to mark picked up")
            }
        }
    }

    fun startDelivery(assignmentId: String) {
        repository.startDelivery(assignmentId)
        _selectedAssignmentForDetail.update { it?.copy(status = "out_for_delivery") }
        showMessage("Out for Delivery! Head to customer location.")
    }

    fun arriveAtDrop(assignmentId: String) {
        repository.arriveAtDrop(assignmentId)
        _selectedAssignmentForDetail.update { it?.copy(status = "arrived_drop") }
        showMessage("Arrived at drop location. Enter delivery OTP.")
    }

    fun completeDelivery(assignmentId: String, otp: String, photoUrl: String, onCompleted: (Boolean) -> Unit) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.completeDelivery(assignmentId, otp, photoUrl)
            _isActionLoading.value = false
            res.onSuccess {
                _selectedAssignmentForDetail.update { it?.copy(status = "delivered") }
                showMessage("Order delivered successfully! Earnings will update shortly.")
                onCompleted(true)
            }.onFailure {
                showMessage(it.message ?: "Failed to verify OTP. Please try again.")
                onCompleted(false)
            }
        }
    }

    fun requestPayout(amount: Double) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.requestPayout(amount)
            _isActionLoading.value = false
            res.onSuccess {
                showMessage("Payout request of ₹${amount.toInt()} submitted!")
            }.onFailure {
                showMessage(it.message ?: "Failed to submit payout request")
            }
        }
    }

    /**
     * Fetches the real FCM token and registers it in device_tokens. Without Google Play
     * Services there is no push channel; polling still delivers new orders while online.
     */
    fun fetchAndRegisterFcmToken(showToast: Boolean = false) {
        val app = getApplication<Application>()
        val playServices = com.google.android.gms.common.GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(app) == com.google.android.gms.common.ConnectionResult.SUCCESS
        if (!playServices) {
            _isFcmOnline.value = false
            if (showToast) showMessage("Push alerts need Google Play Services. Orders will still sync while online.")
            return
        }

        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result.orEmpty() else ""
                if (token.isBlank()) {
                    Log.w("MainViewModel", "FCM token unavailable: ${task.exception?.message}")
                    _isFcmOnline.value = false
                    if (showToast) showMessage("Could not enable push alerts. Check your internet connection.")
                    return@addOnCompleteListener
                }
                prefs.fcmDeviceToken = token
                _fcmTokenState.value = token
                viewModelScope.launch {
                    val res = repository.registerDeliveryPartnerFcmToken(token)
                    _isFcmOnline.value = res.isSuccess
                    if (showToast) {
                        showMessage(
                            if (res.isSuccess) "Device registered for order alerts!"
                            else "Order alert registration failed: ${res.exceptionOrNull()?.message}"
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "FirebaseMessaging unavailable: ${e.message}")
            _isFcmOnline.value = false
        }
    }

    fun isAssignmentHandled(assignmentId: String): Boolean = repository.isAssignmentHandled(assignmentId)
    fun isAssignmentExpired(assignment: DeliveryAssignment): Boolean = repository.isAssignmentExpired(assignment)

    fun handleIncomingNotificationClick(assignmentId: String) {
        viewModelScope.launch {
            val list = repository.fetchAssignments()
            val target = list.find { it.id == assignmentId }
                ?: incomingAssignmentAlert.value?.takeIf { it.id == assignmentId }
            if (target != null) {
                if (target.status == "assigned" && !repository.isAssignmentHandled(target.id) && !repository.isAssignmentExpired(target)) {
                    repository.setIncomingAssignmentAlert(target)
                    _selectedAssignmentForDetail.value = null
                } else if (target.status in listOf("accepted", "arrived_pickup", "picked_up", "out_for_delivery", "arrived_drop")) {
                    _selectedAssignmentForDetail.value = target
                }
            } else {
                _selectedAssignmentForDetail.value = null
            }
        }
    }

    /** Debug-only: rings the real order alert (sound + full-screen) with a fake offer. */
    fun triggerTestIncomingOrderAlert(context: Context) {
        val testId = "test_${System.currentTimeMillis()}"
        val expiresAt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date(System.currentTimeMillis() + 60_000L))
        OrderAlertNotifier.show(
            context,
            OrderAlert(
                assignmentId = testId,
                title = "New Delivery Request (TEST)",
                storeName = "Sndmart DarkStore Hub",
                storeAddress = "Koppal Road, Main Market, Sindhanur",
                customerAddress = "Ward No 12, Gandhi Nagar, Sindhanur",
                paymentMode = "cash",
                totalAmount = "520",
                deliveryFee = "60",
                expiresAtIso = expiresAt
            )
        )
        showMessage("Test order alert ringing for 60 seconds. Accept/Decline will fail: it is not a real order.")
    }

    fun sendTestNotification(context: Context) {
        try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                1001,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(
                context,
                SndmartFirebaseMessagingService.CHANNEL_DELIVERY_UPDATES
            )
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Sndmart Push Notification")
                .setContentText("FCM setup verified! Real-time alerts and orders are active.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)

            notificationManager.notify(1001, builder.build())
            repository.addNotification("FCM Test Notification", "Push notifications are operational on this device.", "info")
            showMessage("Test notification posted to notification drawer!")
        } catch (e: Exception) {
            Log.e("MainViewModel", "Failed to send test notification: ${e.message}", e)
            showMessage("Notification error: ${e.message}")
        }
    }

    fun upsertBankDetails(
        method: String,
        holderName: String,
        accountNumber: String,
        ifsc: String,
        bankName: String,
        upiId: String?
    ) {
        viewModelScope.launch {
            _isActionLoading.value = true
            val res = repository.upsertBankDetails(method, holderName, accountNumber, ifsc, bankName, upiId)
            _isActionLoading.value = false
            res.onSuccess {
                val current = _authUiState.value
                if (current is AuthUiState.Authenticated) {
                    _authUiState.value = AuthUiState.Authenticated(
                        current.partner.copy(
                            payoutMethod = method,
                            accountHolderName = holderName,
                            accountNumber = accountNumber,
                            ifscCode = ifsc,
                            bankName = bankName,
                            upiId = upiId
                        )
                    )
                }
                showMessage("Bank details saved successfully")
            }.onFailure {
                showMessage(it.message ?: "Failed to save bank details")
            }
        }
    }

    fun loadBankDetails() {
        viewModelScope.launch {
            repository.getBankDetails()
        }
    }

    fun selectAssignmentForDetail(assignment: DeliveryAssignment?) {
        _selectedAssignmentForDetail.value = assignment
    }

    fun dismissIncomingAlert() {
        incomingAssignmentAlert.value?.let { OrderAlertNotifier.cancel(getApplication(), it.id) }
        repository.dismissIncomingAlert()
    }

    private fun formatRupees(amount: Double): String =
        if (amount % 1.0 == 0.0) amount.toLong().toString() else String.format(java.util.Locale.US, "%.2f", amount)

    fun showMessage(msg: String) {
        _userMessage.value = msg
    }

    fun clearUserMessage() {
        _userMessage.value = null
    }

    fun refreshData() {
        viewModelScope.launch {
            _isActionLoading.value = true
            repository.fetchAllBackendData()
            _isActionLoading.value = false
        }
    }

    fun signOut() {
        viewModelScope.launch {
            if (locationTracker.isTracking.value) {
                repository.setOnline(isOnline = false)
            }
            // Must run while the session is still valid, otherwise pushes keep coming.
            repository.deactivateDeviceToken()
            endSession("Signed out successfully")
        }
    }

    private fun endSession(message: String) {
        helperJob?.cancel()
        _helperUi.value = HelperUi()
        ringedHelperIds.clear()
        OrderAlertNotifier.cancelAll(getApplication())
        locationTracker.stopTracking()
        repository.clearData()
        prefs.clearSession()
        _isFcmOnline.value = false
        _selectedAssignmentForDetail.value = null
        _authUiState.value = AuthUiState.Unauthenticated
        showMessage(message)
    }
}
