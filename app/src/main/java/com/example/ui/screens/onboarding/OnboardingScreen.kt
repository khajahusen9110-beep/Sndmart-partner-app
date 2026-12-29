package com.example.ui.screens.onboarding

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.data.model.City
import com.example.data.model.RegistrationForm
import com.example.data.model.RegistrationUi
import com.example.ui.MainViewModel
import com.example.ui.screens.auth.ErrorNote
import com.example.ui.screens.auth.MainButton
import com.example.ui.theme.*

/**
 * The application of a new delivery partner, in three steps. Every change is saved on the server, so the partner can close the app and go on
 * later, on this or another phone, with the same number.
 */
@Composable
fun OnboardingScreen(viewModel: MainViewModel) {
    val ui by viewModel.registration.collectAsState()
    val cities by viewModel.cities.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.saveRegistration() }
    // Sndmart works in one city: nothing to choose
    LaunchedEffect(cities, ui.loading) { if (!ui.loading && ui.loadError == null && viewModel.registrationForm.cityId == null) cities.singleOrNull()?.let { c -> viewModel.changeRegistration { it.copy(cityId = c.id) } } }
    RegistrationContent(
        ui, viewModel.registrationForm, viewModel.registrationStep, cities,
        onChange = { viewModel.changeRegistration(it) }, onStep = { viewModel.goToRegistrationStep(it) },
        onPhoto = { aadhaar, uri -> viewModel.uploadRegistrationPhoto(aadhaar, uri) },
        onSubmit = { viewModel.submitRegistration() }, onLater = { viewModel.leaveRegistration() },
        onRetry = { viewModel.loadRegistration() }, onReloadCities = { viewModel.loadCities(forceRefresh = true) }, onLogout = { viewModel.signOut() }
    )
}

@Composable
fun RegistrationContent(
    ui: RegistrationUi, form: RegistrationForm, step: Int, cities: List<City>,
    onChange: ((RegistrationForm) -> RegistrationForm) -> Unit, onStep: (Int) -> Unit, onPhoto: (aadhaar: Boolean, uri: Uri) -> Unit,
    onSubmit: () -> Unit, onLater: () -> Unit, onRetry: () -> Unit, onReloadCities: () -> Unit, onLogout: () -> Unit
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        when {
            ui.loading -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = EmeraldPrimary) }
            ui.loadError != null -> Column(Modifier.fillMaxSize().padding(inner).padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = Slate400, modifier = Modifier.size(56.dp))
                Text(ui.loadError, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 18.dp))
                MainButton("Try again", false) { onRetry() }
                TextButton(onClick = onLogout) { Text("Log out", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            else -> Form(ui, form, step, cities, onChange, onStep, onPhoto, onSubmit, onLater, onReloadCities, Modifier.padding(inner))
        }
    }
}

@Composable
private fun Form(
    ui: RegistrationUi, form: RegistrationForm, step: Int, cities: List<City>,
    onChange: ((RegistrationForm) -> RegistrationForm) -> Unit, onStep: (Int) -> Unit, onPhoto: (Boolean, Uri) -> Unit,
    onSubmit: () -> Unit, onLater: () -> Unit, onReloadCities: () -> Unit, modifier: Modifier
) {
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(step) { scroll.scrollTo(0) }
    // also after a photo arrived: that change does not come from this screen
    LaunchedEffect(step, form) { problem = null }
    fun edit(f: (RegistrationForm) -> RegistrationForm) { problem = null; onChange(f) }
    fun go(to: Int) { focus.clearFocus(); onStep(to) }
    fun back() { if (step > 1) go(step - 1) else onLater() }
    BackHandler { back() }
    val pickAadhaar = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> onPhoto(true, uri) } }
    val pickLicence = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let { uri -> onPhoto(false, uri) } }
    val image = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    Column(modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text(if (ui.status == "draft") "Become a delivery partner" else "Correct your application", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(listOfNotNull("Step $step of ${RegistrationForm.STEPS}", ui.phone).joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SavedMark(ui.save)
        }
        Steps(step, form, ::go)
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                ui.status == "rejected" -> Note("Sent back by Sndmart: ${ui.reason ?: "please check your details and photos."}", AmberContainer, AmberOnContainer)
                ui.otherLogin != null -> Note("A partner with this contact number is already there. They log in with the number ending in ${ui.otherLogin}. If that is you, log out and use that number.", AmberContainer, AmberOnContainer)
                ui.resumed -> Note("Welcome back. Your answers are saved, go on from here.", EmeraldContainer, EmeraldOnContainer)
            }
            when (step) {
                1 -> Section("About you") {
                    OutlinedTextField(value = form.name, onValueChange = { v -> edit { it.copy(name = v.take(80)) } }, label = { Text("Full name, as on your Aadhaar card") }, singleLine = true, shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words), modifier = Modifier.fillMaxWidth().testTag("onboarding_name_input"))
                    Text("Where do you want to deliver?", fontWeight = FontWeight.SemiBold)
                    if (cities.isEmpty()) TextButton(onClick = onReloadCities) { Text("Load the cities", color = EmeraldPrimary) }
                    cities.forEach { c -> Choice(c.name, Icons.Default.LocationCity, form.cityId == c.id) { edit { it.copy(cityId = c.id) } } }
                }
                2 -> Section("Your vehicle") {
                    RegistrationForm.VEHICLES.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { (id, label) -> Choice(label, if (id == "cycle") Icons.Default.PedalBike else if (id == "ev") Icons.Default.ElectricBike else Icons.Default.TwoWheeler, form.vehicleType == id, Modifier.weight(1f)) { edit { it.copy(vehicleType = id) } } }
                        }
                    }
                    if (form.isCycle) Text("A bicycle needs no number and no driving licence.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else if (form.vehicleType != null) OutlinedTextField(value = form.vehicleNumber, onValueChange = { v -> edit { it.copy(vehicleNumber = v.uppercase().take(16)) } }, label = { Text("Vehicle number") }, placeholder = { Text("KA36AB1234") },
                        singleLine = true, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), modifier = Modifier.fillMaxWidth().testTag("onboarding_vehicle_no_input"))
                }
                else -> {
                    Section("Photos of your documents") {
                        Text("Only the Sndmart team sees them. Take the photo in good light so that every word can be read.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        DocumentRow("Aadhaar card", Icons.Default.Badge, form.aadhaarPath != null, ui.uploadingAadhaar, ui.aadhaarError) { pickAadhaar.launch(image) }
                        if (!form.isCycle) DocumentRow("Driving licence", Icons.Default.CreditCard, form.licencePath != null, ui.uploadingLicence, ui.licenceError) { pickLicence.launch(image) }
                    }
                    Section("Please check once more") {
                        CheckLine("Name", form.name) { go(1) }
                        CheckLine("City", cities.firstOrNull { it.id == form.cityId }?.name.orEmpty()) { go(1) }
                        CheckLine("Vehicle", RegistrationForm.VEHICLES.firstOrNull { it.first == form.vehicleType }?.second.orEmpty()) { go(2) }
                        if (!form.isCycle) CheckLine("Number", form.vehicleNumber) { go(2) }
                    }
                }
            }
            (problem ?: ui.error)?.let { ErrorNote(it) }
            if (step < RegistrationForm.STEPS) MainButton("Next", false, tag = "onboarding_next") { val p = form.problem(step); if (p != null) problem = p else go(step + 1) }
            else MainButton(if (ui.status == "draft") "Send application" else "Send again", ui.submitting, !ui.uploadingAadhaar && !ui.uploadingLicence, "submit_kyc_button") {
                val open = (1..RegistrationForm.STEPS).firstOrNull { form.problem(it) != null }
                when (open) { null -> { problem = null; onSubmit() }; step -> problem = form.problem(step); else -> go(open) }
            }
            TextButton(onClick = onLater, enabled = !ui.submitting, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(if (ui.status == "draft") "Save and finish later" else "Back", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Steps(step: Int, form: RegistrationForm, go: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("About you", "Vehicle", "Documents").forEachIndexed { i, label ->
            val n = i + 1
            val done = form.problem(n) == null
            Column(Modifier.weight(1f).clickable(enabled = n < step || (1 until n).all { form.problem(it) == null }) { go(n) }) {
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(if (n == step) EmeraldPrimary else if (done) EmeraldPrimary.copy(alpha = 0.45f) else Slate200))
                Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (done) Icon(Icons.Default.CheckCircle, contentDescription = "Complete", tint = EmeraldPrimary, modifier = Modifier.size(14.dp).padding(end = 2.dp))
                    Text(label, fontSize = 12.sp, fontWeight = if (n == step) FontWeight.Bold else FontWeight.Medium, color = if (n == step) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SavedMark(save: String) {
    val (label, color) = when (save) { "saving" -> "Saving…" to Slate400; "saved" -> "Saved" to EmeraldPrimary; "failed" -> "Not saved yet" to Color(0xFFB45309); else -> return }
    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color)
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp); content() }
    }
}

@Composable
private fun Note(text: String, back: Color, color: Color) {
    Surface(shape = RoundedCornerShape(14.dp), color = back, modifier = Modifier.fillMaxWidth()) { Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(12.dp)) }
}

@Composable
private fun Choice(label: String, icon: ImageVector, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = if (on) EmeraldContainer else MaterialTheme.colorScheme.surface, border = BorderStroke(if (on) 2.dp else 1.dp, if (on) EmeraldPrimary else Slate200), modifier = modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = if (on) EmeraldPrimary else Slate600, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = if (on) EmeraldOnContainer else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun CheckLine(label: String, value: String, onEdit: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onEdit), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp))
        Text(value.ifBlank { "Missing" }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (value.isBlank()) StatusRejectedRed else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Icon(Icons.Default.Edit, contentDescription = "Change $label", tint = Slate400, modifier = Modifier.size(16.dp))
    }
}

/** One document: not there yet, on its way, or uploaded (also when it was uploaded days ago). */
@Composable
private fun DocumentRow(title: String, icon: ImageVector, uploaded: Boolean, uploading: Boolean, error: String?, onPick: () -> Unit) {
    val color = if (uploaded) EmeraldPrimary else if (error != null) Color(0xFFB91C1C) else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = RoundedCornerShape(12.dp), color = if (uploaded) EmeraldContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, if (uploaded) EmeraldPrimary.copy(alpha = 0.4f) else Slate200),
        modifier = Modifier.fillMaxWidth().clickable(enabled = !uploading, onClick = onPick)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (uploading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = EmeraldPrimary) else Icon(if (uploaded) Icons.Default.CheckCircle else icon, contentDescription = null, tint = color)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(if (uploading) "Uploading…" else error ?: if (uploaded) "Uploaded" else "Not uploaded yet", fontSize = 13.sp, color = color)
            }
            Text(if (uploading) "" else if (uploaded) "Change" else if (error != null) "Try again" else "Choose photo", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = EmeraldPrimary)
        }
    }
}
