package com.example.rename

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.example.R
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.example.ui.components.AppPermissionGateScreen
import com.example.ui.components.DepositDueScreen
import com.example.ui.components.GoOnlineRequirement
import com.example.ui.screens.auth.PhoneLogin
import com.example.ui.theme.MyApplicationTheme

/** Temporary: pictures before and after the rename. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi", sdk = [36], application = android.app.Application::class)
class RenameShotsTest {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { MyApplicationTheme { Surface(Modifier.fillMaxSize(), color = Color(0xFFF1F5F9)) { content() } } }
        rule.mainClock.advanceTimeBy(1500)
        captureScreenRoboImage("src/test/screenshots/rename/$name.png")
    }

    @Composable private fun Phone(title: String, body: String) {
        val c = LocalContext.current
        val logo = listOf("myzaar_logo", "sndmart_logo").map { c.resources.getIdentifier(it, "drawable", c.packageName) }.first { it != 0 }
        val app = c.getString(R.string.app_name)
        Column(Modifier.fillMaxSize().background(Color(0xFF334155)).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(40.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("$app  •  now", fontSize = 12.sp, color = Color(0xFF64748B))
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F172A))
                    Text(body, fontSize = 14.sp, color = Color(0xFF334155))
                }
                Image(ContextCompat.getDrawable(c, logo)!!.toBitmap(256, 256).asImageBitmap(), null, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)))
            }
            Spacer(Modifier.height(150.dp))
            Image(ContextCompat.getDrawable(c, R.mipmap.ic_launcher)!!.toBitmap(288, 288).asImageBitmap(), null, Modifier.size(84.dp).clip(CircleShape))
            Spacer(Modifier.height(8.dp))
            Text(app, fontSize = 16.sp, color = Color.White)
        }
    }

    @Test fun a_phone() = shot("1_phone") { Phone("New Delivery Request", "Sample order for the picture") }
    @Test fun b_login() = shot("2_login") { PhoneLogin({ _, _ -> }, { _, _, _ -> }, {}) }
    @Test fun c_deposit() = shot("3_deposit") { DepositDueScreen(500.0, false, {}, {}, {}) }
    @Test fun d_permission() = shot("4_permission") { AppPermissionGateScreen(listOf(GoOnlineRequirement.LOCATION, GoOnlineRequirement.BACKGROUND_LOCATION)) }
}
