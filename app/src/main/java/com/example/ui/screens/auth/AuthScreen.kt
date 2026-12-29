package com.example.ui.screens.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.MainViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.delay

/**
 * Login and registration in one: mobile number, then the 6-digit code. No password.
 * The same number works in the Sndmart customer app and the vendor app too.
 */
@Composable
fun AuthScreen(viewModel: MainViewModel) {
    var usePassword by rememberSaveable { mutableStateOf(false) }
    if (usePassword) PasswordLogin(viewModel) { usePassword = false }
    else PhoneLogin(viewModel::sendLoginCode, viewModel::loginWithCode) { usePassword = true }
}

@Composable
fun PhoneLogin(
    onSendCode: (phone: String, onResult: (String?) -> Unit) -> Unit,
    onVerify: (phone: String, code: String, onResult: (String?) -> Unit) -> Unit,
    onUsePassword: () -> Unit
) {
    var phone by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var codeSent by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resendIn by rememberSaveable { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val codeFocus = remember { FocusRequester() }

    LaunchedEffect(resendIn) { if (resendIn > 0) { delay(1000); resendIn -= 1 } }
    LaunchedEffect(codeSent) { if (codeSent) runCatching { codeFocus.requestFocus() } }
    BackHandler(enabled = codeSent && !busy) { codeSent = false; code = ""; error = null }

    fun send() {
        if (busy) return
        if (!Regex("^[6-9]\\d{9}$").matches(phone)) { error = "Enter your 10-digit mobile number."; return }
        busy = true; error = null; focus.clearFocus()
        onSendCode(phone) { problem ->
            busy = false
            if (problem == null) { codeSent = true; code = ""; resendIn = 45 } else error = problem
        }
    }
    fun verify() {
        if (busy) return
        if (code.length != 6) { error = "Enter the 6-digit code."; return }
        busy = true; error = null; focus.clearFocus()
        onVerify(phone, code) { problem -> busy = false; if (problem != null) { error = problem; code = "" } }
    }

    LoginFrame {
        Text(if (codeSent) "Enter the code" else "Log in or register", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
        Text(
            if (codeSent) "We sent a 6-digit code to +91 $phone on WhatsApp. If WhatsApp does not work, it comes as an SMS."
            else "Enter your mobile number. No password needed. New here? The same number registers you as a delivery partner.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        error?.let { ErrorNote(it) }
        if (!codeSent) {
            PhoneField(phone, !busy, ImeAction.Done, "login_phone_input", { send() }) { phone = it; error = null }
            MainButton("Get the code", busy, phone.length == 10, "get_code_button") { send() }
        } else {
            OutlinedTextField(
                value = code, onValueChange = { v -> code = v.filter(Char::isDigit).take(6); error = null; if (code.length == 6) verify() },
                label = { Text("6-digit code") }, singleLine = true, enabled = !busy, shape = RoundedCornerShape(12.dp),
                textStyle = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = 8.sp, textAlign = TextAlign.Center),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { verify() }),
                modifier = Modifier.fillMaxWidth().focusRequester(codeFocus).testTag("otp_input")
            )
            MainButton("Continue", busy, code.length == 6, "verify_button") { verify() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { codeSent = false; code = ""; error = null }, enabled = !busy, contentPadding = PaddingValues(4.dp)) { Text("Change number", color = EmeraldPrimary) }
                TextButton(onClick = { send() }, enabled = !busy && resendIn == 0, contentPadding = PaddingValues(4.dp)) {
                    Text(if (resendIn > 0) "New code in ${resendIn}s" else "Send a new code", color = if (resendIn > 0) Slate400 else EmeraldPrimary)
                }
            }
        }
        Text("Your registration is saved. If you stop in between, log in with the same number and go on from there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onUsePassword, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("use_password_button")) { Text("Log in with a password", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The old way in, for accounts that have a password. */
@Composable
private fun PasswordLogin(viewModel: MainViewModel, onUseCode: () -> Unit) {
    var phone by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    val busy by viewModel.isActionLoading.collectAsState()
    val focus = LocalFocusManager.current
    BackHandler(enabled = !busy) { onUseCode() }
    fun login() {
        focus.clearFocus()
        if (phone.length != 10) viewModel.showMessage("Please enter a valid 10-digit mobile number")
        else if (password.isBlank()) viewModel.showMessage("Please enter your password")
        else viewModel.signInWithPhone(phone, password)
    }
    LoginFrame {
        Text("Log in with a password", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
        PhoneField(phone, !busy, ImeAction.Next, "password_phone_input", { focus.moveFocus(FocusDirection.Down) }) { phone = it }
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text("Password") }, singleLine = true, enabled = !busy, shape = RoundedCornerShape(12.dp),
            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
            trailingIcon = { IconButton(onClick = { visible = !visible }) { Icon(if (visible) Icons.Default.Visibility else Icons.Default.VisibilityOff, contentDescription = if (visible) "Hide password" else "Show password") } },
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { login() }),
            modifier = Modifier.fillMaxWidth().testTag("login_password_input")
        )
        TextButton(onClick = { forgot = true }, modifier = Modifier.align(Alignment.End).testTag("forgot_password_button"), contentPadding = PaddingValues(4.dp)) { Text("Forgot password?", color = EmeraldPrimary) }
        MainButton("Log in", busy, true, "login_button") { login() }
        TextButton(onClick = onUseCode, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Log in with a code instead", color = EmeraldPrimary, fontWeight = FontWeight.SemiBold) }
    }
    if (forgot) ForgotPasswordDialog(viewModel, phone, busy) { forgot = false }
}

@Composable
private fun LoginFrame(content: @Composable ColumnScope.() -> Unit) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
        ) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(listOf(EmeraldPrimary, TealSecondary))), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.TwoWheeler, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text("Sndmart Partner", style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold), color = MaterialTheme.colorScheme.onBackground)
            Text("For delivery partners", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
            }
        }
    }
}

@Composable
private fun PhoneField(value: String, enabled: Boolean, ime: ImeAction, tag: String, onIme: () -> Unit, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { onValue(cleanMobile(it)) }, label = { Text("Mobile number") }, singleLine = true, enabled = enabled, shape = RoundedCornerShape(12.dp),
        prefix = { Text("+91 ", fontWeight = FontWeight.Bold, color = EmeraldPrimary) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ime), keyboardActions = KeyboardActions(onDone = { onIme() }, onNext = { onIme() }),
        modifier = Modifier.fillMaxWidth().testTag(tag)
    )
}

@Composable
internal fun MainButton(label: String, busy: Boolean, enabled: Boolean = true, tag: String = "", onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth().height(52.dp).testTag(tag), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.5.dp) else Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
internal fun ErrorNote(text: String) {
    Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFFFEF2F2), modifier = Modifier.fillMaxWidth()) {
        Text(text, color = Color(0xFFB91C1C), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(12.dp))
    }
}

/** What people type or paste ("+91 98765 43210", "098765 43210") as the 10 digits. */
internal fun cleanMobile(v: String): String {
    val d = v.filter(Char::isDigit)
    return (if (d.length > 10) d.removePrefix("0").let { if (it.length > 10) it.removePrefix("91") else it } else d).take(10)
}

/** A code to the registered number, then a new password. */
@Composable
private fun ForgotPasswordDialog(viewModel: MainViewModel, phone: String, isActionLoading: Boolean, onClose: () -> Unit) {
    var forgotMobile by remember { mutableStateOf(phone) }
    var codeSent by remember { mutableStateOf(false) }
    var resetOtp by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    AlertDialog(
        modifier = com.example.util.TapFeedbackModifier,
        onDismissRequest = { if (!isActionLoading) onClose() },
        title = { Text("Reset Password") },
        text = {
            Column {
                Text(
                    text = if (!codeSent) {
                        "Enter your registered 10-digit mobile number. We will send an SMS code to reset your password."
                    } else {
                        "Enter the 6-digit code sent to +91 $forgotMobile and choose a new password."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = forgotMobile,
                    onValueChange = { input ->
                        val digits = input.filter { it.isDigit() }
                        forgotMobile = if (digits.startsWith("91") && digits.length > 10) {
                            digits.drop(2).take(10)
                        } else {
                            digits.take(10)
                        }
                    },
                    enabled = !codeSent,
                    label = { Text("Mobile Number (10 digits)") },
                    prefix = { Text("+91 ", fontWeight = FontWeight.Bold, color = EmeraldPrimary) },
                    leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null, tint = EmeraldPrimary) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth()
                )
                if (codeSent) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = resetOtp,
                        onValueChange = { resetOtp = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text("SMS Code") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("New Password (min 6 characters)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isActionLoading,
                onClick = {
                    when {
                        forgotMobile.length != 10 ->
                            viewModel.showMessage("Please enter a valid 10-digit mobile number")
                        !codeSent ->
                            viewModel.requestPasswordReset(forgotMobile) { sent -> codeSent = sent }
                        resetOtp.length != 6 ->
                            viewModel.showMessage("Please enter the 6-digit SMS code")
                        newPassword.length < 6 ->
                            viewModel.showMessage("Password must be at least 6 characters long")
                        else ->
                            viewModel.resetPasswordWithOtp(forgotMobile, resetOtp, newPassword) { ok ->
                                if (ok) onClose()
                            }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldPrimary)
            ) {
                Text(if (codeSent) "Reset Password" else "Send SMS Code")
            }
        },
        dismissButton = {
            TextButton(onClick = { onClose() }, enabled = !isActionLoading) {
                Text("Cancel")
            }
        }
    )
}
