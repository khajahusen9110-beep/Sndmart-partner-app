package com.example.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.example.data.model.IncentiveSlab
import com.example.data.model.IncentiveStatus
import com.example.data.model.WeeklyDay
import com.example.data.model.WeeklyHistory
import com.example.data.model.WeeklyIncentive
import com.example.ui.screens.dashboard.IncentiveCard
import com.example.ui.screens.dashboard.IncentiveScreenContent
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
 * Pictures of the incentive card and screen with targets that add up (5 = +50, 8 = +80, 12 = +120),
 * drawn with the real composables and sample data. Written to app/build/previews/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class IncentivePreviewScreenshotTest {
    @get:Rule val composeTestRule = createComposeRule()

    // 9 orders today: the 5 and 8 targets are done (50 + 80 = 130), 3 more for +120.
    private val status = IncentiveStatus(
        enabled = true,
        todayDeliveries = 9,
        slabs = listOf(IncentiveSlab(5, 50.0, true, 50.0), IncentiveSlab(8, 130.0, true, 80.0), IncentiveSlab(12, 250.0, false, 120.0)),
        earnedToday = 130.0, dailyToday = 130.0,
        acceptancePct = 94, acceptanceOffers = 32, minAcceptancePct = 80, minOffers = 5,
        weekly = WeeklyIncentive(
            weekStart = "2026-12-14", deliveries = 41, activeDays = 5, minActiveDays = 4,
            slabs = listOf(IncentiveSlab(30, 300.0, true, 300.0), IncentiveSlab(50, 700.0, false, 400.0), IncentiveSlab(80, 1500.0, false, 800.0)),
            days = listOf(WeeklyDay("2026-12-14", 8), WeeklyDay("2026-12-15", 10), WeeklyDay("2026-12-16", 7), WeeklyDay("2026-12-17", 7), WeeklyDay("2026-12-18", 9)),
            history = listOf(WeeklyHistory("2026-12-07", 52, 700.0), WeeklyHistory("2026-11-30", 36, 300.0)),
            earnedWeek = 300.0, acceptancePct = 94, minAcceptancePct = 80, acceptanceOk = true
        )
    )

    private fun snap(name: String) {
        composeTestRule.waitForIdle()
        composeTestRule.onRoot().captureRoboImage(filePath = "build/previews/$name.png")
    }

    @Test fun incentive_card() {
        composeTestRule.setContent {
            MyApplicationTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.padding(16.dp)) { IncentiveCard(status) {} }
                }
            }
        }
        snap("incentive_1_card")
    }

    @Test @Config(qualifiers = "+h1500dp")
    fun incentive_screen_daily_targets() {
        composeTestRule.setContent { MyApplicationTheme { IncentiveScreenContent(status) {} } }
        snap("incentive_2_screen")
    }

    @Test @Config(qualifiers = "+h1150dp")
    fun incentive_screen_weekly_targets() {
        composeTestRule.setContent { MyApplicationTheme { IncentiveScreenContent(status.copy(dailyEnabled = false)) {} } }
        snap("incentive_3_weekly")
    }
}
