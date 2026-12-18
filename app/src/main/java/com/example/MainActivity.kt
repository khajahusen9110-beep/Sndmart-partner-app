package com.example

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import com.example.data.model.DeliveryAssignment
import com.example.ui.AuthUiState
import com.example.ui.MainViewModel
import com.example.ui.components.DeliveryTopAppBar
import com.example.ui.components.MaintenanceBanner
import com.example.ui.components.AppGateRequirements
import com.example.ui.components.CashSettlementScreen
import com.example.ui.components.DepositDueScreen
import com.example.ui.components.AppPermissionGateScreen
import com.example.ui.components.rememberMissingGoOnlineRequirements
import com.example.ui.screens.auth.AuthScreen
import com.example.ui.screens.dashboard.DashboardScreen
import com.example.ui.screens.dashboard.HelperTab
import com.example.ui.screens.delivery.ActiveDeliveryDetailScreen
import com.example.ui.screens.delivery.DeliveriesScreen
import com.example.ui.screens.earnings.EarningsScreen
import com.example.ui.screens.notifications.NotificationsBottomSheet
import com.example.ui.screens.onboarding.OnboardingScreen
import com.example.ui.screens.onboarding.ReviewStatusScreen
import com.example.ui.screens.profile.ProfileScreen
import com.example.ui.screens.update.BlockingUpdateScreen
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MyApplicationTheme

enum class MainNavigationTab(val title: String, val icon: ImageVector) {
    DASHBOARD("Dashboard", Icons.Default.Dashboard),
    DELIVERIES("Orders", Icons.Default.TwoWheeler),
    HELPER("Helper", Icons.Default.Handyman),
    EARNINGS("Earnings", Icons.Default.AccountBalanceWallet),
    PROFILE("Profile", Icons.Default.Person)
}

class MainActivity : ComponentActivity(), com.razorpay.PaymentResultWithDataListener {
    private val viewModel: MainViewModel by viewModels()

    private val appUpdateManager by lazy { AppUpdateManagerFactory.create(this) }

    // If the partner backs out of Play's update screen the blocking screen stays up,
    // so the result needs no handling here.
    private val updateLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }

    /**
     * Starts Google Play's full-screen in-app update. Falls back to the Play Store listing
     * when Play cannot offer it (app not installed from Play, update not yet rolled out to
     * this device, or no Play Store).
     */
    private fun startAppUpdate() {
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                    info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
                val inProgress = info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
                if (available || inProgress) {
                    try {
                        appUpdateManager.startUpdateFlowForResult(
                            info,
                            updateLauncher,
                            AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                        )
                        return@addOnSuccessListener
                    } catch (e: Exception) {
                        // Fall through to the store listing.
                    }
                }
                openPlayStoreListing()
            }
            .addOnFailureListener { openPlayStoreListing() }
    }

    private fun openPlayStoreListing() {
        val pkg = BuildConfig.APPLICATION_ID
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
            .setPackage("com.android.vending")
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
        try {
            startActivity(market)
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(web)
            } catch (e: ActivityNotFoundException) {
                viewModel.showMessage("Please update the app from the Play Store")
            }
        }
    }

    /** Resumes an immediate update that was interrupted (e.g. the app went to background). */
    private fun resumeInterruptedUpdate() {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
            if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                try {
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        updateLauncher,
                        AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()
                    )
                } catch (e: Exception) {
                    // Blocking screen stays up; the partner can tap Update again.
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleNavigateIntent(intent)

        setContent {
            MyApplicationTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().then(com.example.util.TapFeedbackModifier)) {
                    MainAppRoot(viewModel = viewModel, onUpdateApp = ::startAppUpdate, onPayCash = ::startCashPayment, onPayDeposit = ::startDepositPayment)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigateIntent(intent)
    }

    private fun handleNavigateIntent(intent: Intent?) {
        if (intent?.action == ACTION_ACCEPT_ORDER) {
            val id = intent.getStringExtra(EXTRA_ASSIGNMENT_ID).orEmpty()
            // Consume it so a configuration change does not accept twice.
            intent.action = null
            if (id.isNotBlank()) viewModel.respondToAssignment(id, accept = true)
            return
        }
        if (intent?.action == ACTION_ACCEPT_HELPER) {
            val id = intent.getStringExtra(EXTRA_ASSIGNMENT_ID).orEmpty()
            intent.action = null
            if (id.isNotBlank()) viewModel.acceptHelper(id)
            return
        }
        intent?.getStringExtra(EXTRA_OPEN_SCREEN)?.takeIf { it.isNotBlank() }?.let { name ->
            intent.removeExtra(EXTRA_OPEN_SCREEN)
            viewModel.requestOpenScreen(name)
            return
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_HELPER, false) == true) {
            intent.removeExtra(EXTRA_OPEN_HELPER)
            viewModel.openHelperTab()
            return
        }
        val assignmentId = intent?.getStringExtra("assignment_id")
            ?: intent?.getStringExtra("assignmentId")
            ?: intent?.getStringExtra("EXTRA_NAVIGATE_ASSIGNMENT_ID")
            ?: intent?.getStringExtra("order_id")
            ?: intent?.getStringExtra("orderId")
        if (!assignmentId.isNullOrBlank()) {
            viewModel.handleIncomingNotificationClick(assignmentId)
        }
    }

    companion object {
        /** "Accept" on the new-order notification. */
        const val ACTION_ACCEPT_ORDER = "com.sndmart.delivery.action.ACCEPT_ORDER"
        const val EXTRA_ASSIGNMENT_ID = "accept_assignment_id"

        /** "Accept" on a Quick Helper request notification, and the extra that opens the Helper tab. */
        const val ACTION_ACCEPT_HELPER = "com.sndmart.delivery.action.ACCEPT_HELPER"
        const val EXTRA_OPEN_HELPER = "open_helper_tab"

        /** A push opens that screen: "incentives", "earnings", "slots" or "home". */
        const val EXTRA_OPEN_SCREEN = "open_screen"

        /** True while the app is on screen; a new offer then opens full screen directly. */
        @Volatile
        var isVisible = false
            private set
    }

    /** Razorpay result for the COD cash settlement: the server confirms it, then the app unblocks by itself. */
    override fun onPaymentSuccess(razorpayPaymentId: String?, data: com.razorpay.PaymentData?) {
        viewModel.onCashPaymentResult(data?.orderId, razorpayPaymentId ?: data?.paymentId, data?.signature, failed = false)
    }

    override fun onPaymentError(code: Int, response: String?, data: com.razorpay.PaymentData?) {
        // Cancelled or failed on screen: still ask the server, because the money may have gone through.
        viewModel.onCashPaymentResult(data?.orderId, data?.paymentId, null, failed = true)
    }

    private fun startCashPayment(amount: Double) {
        viewModel.payCashOnline(amount) { order, phone ->
            com.example.util.CashPaymentCheckout.open(this, order, phone)
                .onFailure { viewModel.showMessage("Could not open the payment screen") }
        }
    }

    private fun startDepositPayment() {
        viewModel.payDeposit { order, phone ->
            com.example.util.CashPaymentCheckout.open(this, order, phone, "Security deposit")
                .onFailure { viewModel.showMessage("Could not open the payment screen") }
        }
    }

    override fun onResume() {
        super.onResume()
        isVisible = true
        viewModel.onAppResume()
        if (viewModel.isUpdateRequired.value) resumeInterruptedUpdate()
    }

    override fun onPause() {
        isVisible = false
        super.onPause()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppRoot(viewModel: MainViewModel, onUpdateApp: () -> Unit = {}, onPayCash: (Double) -> Unit = {}, onPayDeposit: () -> Unit = {}) {
    val authState by viewModel.authUiState.collectAsState()
    val userMessage by viewModel.userMessage.collectAsState()
    val selectedAssignment by viewModel.selectedAssignmentForDetail.collectAsState()
    val notifications by viewModel.notifications.collectAsState()
    val dataFetchError by viewModel.dataFetchError.collectAsState()
    val isDataLoading by viewModel.isDataLoading.collectAsState()
    val isUpdateRequired by viewModel.isUpdateRequired.collectAsState()
    val blockingUpdateInfo by viewModel.blockingUpdateInfo.collectAsState()
    val optionalUpdateInfo by viewModel.optionalUpdateInfo.collectAsState()
    val maintenanceModeActive by viewModel.maintenanceModeActive.collectAsState()
    val maintenanceMessage by viewModel.maintenanceMessage.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    var showNotificationsSheet by remember { mutableStateOf(false) }
    var currentTab by remember { mutableStateOf(MainNavigationTab.DASHBOARD) }
    val helperUi by viewModel.helperUi.collectAsState()
    val openHelperCount by viewModel.openHelperTab.collectAsState()
    // remote control (banners, notices, flags from the City Admin): load now, refresh about hourly
    val remoteContext = LocalContext.current
    LaunchedEffect(Unit) {
        com.example.remote.RemoteConfigStore.load(remoteContext)
        while (true) { viewModel.refreshRemoteConfig(remoteContext); kotlinx.coroutines.delay(60 * 60_000L) }
    }
    LaunchedEffect(Unit) {
        com.example.remote.RemoteActions.handler = { name ->
            when (name) {
                "helper" -> viewModel.openHelperTab()
                "incentives" -> viewModel.requestOpenScreen("incentives")
                "slots" -> viewModel.requestOpenScreen("slots")
                "earnings" -> currentTab = MainNavigationTab.EARNINGS
                "orders" -> currentTab = MainNavigationTab.DELIVERIES
                "home" -> currentTab = MainNavigationTab.DASHBOARD
            }
        }
    }
    // an incentive push opens the Dashboard (its incentive screen), a wallet push opens Earnings
    val openScreen by viewModel.openScreen.collectAsState()
    LaunchedEffect(openScreen) {
        when (openScreen) {
            "earnings" -> { currentTab = MainNavigationTab.EARNINGS; viewModel.clearOpenScreen() }
            "incentives", "slots" -> currentTab = MainNavigationTab.DASHBOARD
            "home" -> { currentTab = MainNavigationTab.DASHBOARD; viewModel.clearOpenScreen() }
        }
    }
    // an accepted request or a helper notification opens the Helper tab
    LaunchedEffect(openHelperCount) { if (openHelperCount > 0) currentTab = MainNavigationTab.HELPER }
    // the tab disappears when the partner is not a helper (any more)
    LaunchedEffect(helperUi.showTab, helperUi.loaded) { if (helperUi.loaded && !helperUi.showTab && currentTab == MainNavigationTab.HELPER) currentTab = MainNavigationTab.DASHBOARD }

    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.fetchAndRegisterFcmToken()
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.fetchAndRegisterFcmToken()
            }
        } else {
            viewModel.fetchAndRegisterFcmToken()
        }
    }

    LaunchedEffect(userMessage) {
        userMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearUserMessage()
        }
    }

    if (isUpdateRequired) {
        BlockingUpdateScreen(
            updateInfo = blockingUpdateInfo,
            onUpdateNow = onUpdateApp,
            onCheckAgain = { viewModel.runStartupChecks() }
        )
        return
    }

    // Full-screen alerts (Android 14+) are mandatory: the app stays on this screen until allowed (re-checked whenever the partner comes back from Settings).
    val missingGate = rememberMissingGoOnlineRequirements().filter { it in AppGateRequirements }
    if (missingGate.isNotEmpty()) {
        AppPermissionGateScreen(missing = missingGate)
        return
    }

    // COD cash at the city limit: only the settlement screen until the city admin verifies it.
    val cashStatus by viewModel.cashStatus.collectAsState()
    val isActionLoading by viewModel.isActionLoading.collectAsState()
    val settleStatus = cashStatus?.takeIf { it.mustSettle && authState is AuthUiState.Authenticated }
    if (settleStatus != null) {
        Box(Modifier.fillMaxSize()) {
            CashSettlementScreen(
                status = settleStatus,
                isLoading = isActionLoading,
                onRefresh = { viewModel.refreshCashStatus() },
                onSubmit = { utr, amount, done -> viewModel.submitCashSettlement(utr, amount, done) },
                onPayOnline = onPayCash,
                onSignOut = { viewModel.signOut() }
            )
            SnackbarHost(snackbarHostState, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
        return
    }

    // A new partner approved in a city that asks for a security deposit: pay it before working.
    val workStatus by viewModel.workStatus.collectAsState()
    val depositStatus = workStatus?.takeIf { it.depositDue && cashStatus?.hasActiveDelivery != true && authState is AuthUiState.Authenticated }
    if (depositStatus != null) {
        Box(Modifier.fillMaxSize()) {
            DepositDueScreen(
                amount = depositStatus.depositAmount,
                isLoading = isActionLoading,
                onPay = onPayDeposit,
                onRefresh = { viewModel.refreshWorkStatus() },
                onSignOut = { viewModel.signOut() }
            )
            SnackbarHost(snackbarHostState, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
        return
    }

    optionalUpdateInfo?.let { info ->
        AlertDialog(
            modifier = com.example.util.TapFeedbackModifier,
            onDismissRequest = { viewModel.dismissOptionalUpdate() },
            icon = { Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = EmeraldPrimary) },
            title = { Text("Update available") },
            text = {
                Text(
                    listOfNotNull(
                        info.latestVersion?.let { "Version $it is available on the Play Store." },
                        info.updateMessage?.takeIf { it.isNotBlank() }
                    ).joinToString("\n\n")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissOptionalUpdate()
                        onUpdateApp()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
                ) { Text("Update") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissOptionalUpdate() }) { Text("Later") }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (val state = authState) {
            is AuthUiState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    CircularProgressIndicator(color = EmeraldPrimary)
                }
            }

            is AuthUiState.Unauthenticated -> {
                AuthScreen(viewModel = viewModel)
            }

            is AuthUiState.OnboardingRequired -> {
                OnboardingScreen(viewModel = viewModel)
            }

            is AuthUiState.UnderReview -> {
                ReviewStatusScreen(
                    partner = state.partner,
                    isRejected = false,
                    viewModel = viewModel
                )
            }

            is AuthUiState.Rejected -> {
                ReviewStatusScreen(
                    partner = state.partner,
                    isRejected = true,
                    rejectionReason = state.reason,
                    viewModel = viewModel
                )
            }

            is AuthUiState.Authenticated -> {
                val partner = state.partner

                if (selectedAssignment != null) {
                    // Focused Active Assignment Detail & Step-by-Step flow
                    // key: switching to another shop of a multi-shop trip starts that shop's screen fresh (photo, OTP)
                    key(selectedAssignment!!.id) {
                        ActiveDeliveryDetailScreen(
                            assignment = selectedAssignment!!,
                            viewModel = viewModel,
                            onBack = { viewModel.selectAssignmentForDetail(null) }
                        )
                    }
                } else {
                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        topBar = {
                            DeliveryTopAppBar(
                                title = when (currentTab) {
                                    MainNavigationTab.DASHBOARD -> "Sndmart Partner"
                                    MainNavigationTab.DELIVERIES -> "Deliveries"
                                    MainNavigationTab.HELPER -> "Quick Helper"
                                    MainNavigationTab.EARNINGS -> "Earnings & Payouts"
                                    MainNavigationTab.PROFILE -> "My Profile"
                                },
                                subtitle = if (currentTab == MainNavigationTab.DASHBOARD) {
                                    if (partner.isOnline) "Status: Online (Active)" else "Status: Offline"
                                } else null,
                                isOnline = partner.isOnline,
                                isAvailable = partner.isAvailable,
                                isGpsActive = viewModel.isTrackingLocation.collectAsState().value,
                                unreadNotifCount = notifications.count { !it.isRead },
                                onNotificationsClick = { showNotificationsSheet = true },
                                onRefreshClick = { viewModel.refreshAllData() }
                            )
                        },
                        bottomBar = {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                tonalElevation = 6.dp
                            ) {
                                MainNavigationTab.values().filter { it != MainNavigationTab.HELPER || helperUi.showTab }.forEach { tab ->
                                    val isSelected = currentTab == tab
                                    NavigationBarItem(
                                        selected = isSelected,
                                        onClick = { currentTab = tab },
                                        icon = {
                                            if (tab == MainNavigationTab.HELPER && helperUi.badge > 0) {
                                                BadgedBox(badge = { Badge { Text("${helperUi.badge}") } }) {
                                                    Icon(imageVector = tab.icon, contentDescription = tab.title)
                                                }
                                            } else {
                                                Icon(
                                                    imageVector = tab.icon,
                                                    contentDescription = tab.title
                                                )
                                            }
                                        },
                                        label = {
                                            Text(
                                                text = tab.title,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = EmeraldPrimary,
                                            selectedTextColor = EmeraldPrimary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                        ),
                                        modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    ) { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            AnimatedVisibility(
                                visible = maintenanceModeActive,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                MaintenanceBanner(
                                    message = maintenanceMessage
                                        ?: "New orders are temporarily paused platform-wide. You can still complete any deliveries already assigned to you."
                                )
                            }

                            AnimatedVisibility(
                                visible = dataFetchError != null,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Warning,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = dataFetchError ?: "",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                                            )
                                        }
                                        TextButton(
                                            onClick = { viewModel.refreshAllData() }
                                        ) {
                                            Text("Retry", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            if (isDataLoading) {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = EmeraldPrimary
                                )
                            }

                            Box(modifier = Modifier.fillMaxSize()) {
                                when (currentTab) {
                                    MainNavigationTab.DASHBOARD -> {
                                        DashboardScreen(
                                            partner = partner,
                                            viewModel = viewModel,
                                            onNavigateToDeliveries = { currentTab = MainNavigationTab.DELIVERIES },
                                            onNavigateToEarnings = { currentTab = MainNavigationTab.EARNINGS },
                                            onOpenAssignmentDetail = { assignment ->
                                                viewModel.selectAssignmentForDetail(assignment)
                                            }
                                        )
                                    }

                                    MainNavigationTab.DELIVERIES -> {
                                        DeliveriesScreen(
                                            viewModel = viewModel,
                                            onOpenAssignmentDetail = { assignment ->
                                                viewModel.selectAssignmentForDetail(assignment)
                                            }
                                        )
                                    }

                                    MainNavigationTab.HELPER -> {
                                        HelperTab(viewModel = viewModel)
                                    }

                                    MainNavigationTab.EARNINGS -> {
                                        EarningsScreen(onPayCash = onPayCash, viewModel = viewModel)
                                    }

                                    MainNavigationTab.PROFILE -> {
                                        ProfileScreen(
                                            partner = partner,
                                            viewModel = viewModel
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Screens outside the main tab scaffold have no snackbar host of their own.
        val showsTabScaffold = authState is AuthUiState.Authenticated && selectedAssignment == null
        if (!showsTabScaffold) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
            )
        }

        // Notifications Bottom Sheet
        if (showNotificationsSheet) {
            NotificationsBottomSheet(
                notifications = notifications,
                onDismiss = { showNotificationsSheet = false }
            )
        }
    }
}
