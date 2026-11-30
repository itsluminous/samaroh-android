package com.itsluminous.samaroh.e2e

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.feature.onboarding.ui.BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.CREATE_BUSINESS_ROW_TEST_TAG
import com.itsluminous.samaroh.feature.onboarding.ui.PickBusinessScreen
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * ADR-116 first-sign-in picker on a device, per locale and theme. The hermetic suite pins
 * Supabase unconfigured (TestAuthModule), so a real sign-in cannot run here; the step that
 * decides to show the picker is covered by `OnboardingViewModelTest`, and this test renders
 * the picker the step shows: three businesses in order, nothing marked current, Create new
 * business last, rendered in the run's language (resources resolved under [localeTag]).
 */
abstract class PickBusinessScreenDeviceTest(
    private val localeTag: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val localized: Context by lazy {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(app.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(localeTag))) }
        app.createConfigurationContext(config)
    }

    private val choices =
        listOf(
            BusinessChoice(Fixtures.business(id = "biz-a", name = "Krishna Vatika"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-b", name = "Shree Ganesh Marriage Hall"), isOwner = true),
            BusinessChoice(Fixtures.business(id = "biz-c", name = "Royal Banquet & Lawns"), isOwner = false),
        )

    private fun screenshot(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("screenshotDir") ?: return
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val app = ApplicationProvider.getApplicationContext<Context>()
        val out = File(app.getExternalFilesDir(null), dir).apply { mkdirs() }
        File(out, "$name-$localeTag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun picker_listsBusinesses_createLast_localized() {
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides localized.resources.configuration) {
                SamarohTheme(darkTheme = dark, dynamicColor = false) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
                        PickBusinessScreen(businesses = choices, onPick = {}, onCreate = {})
                    }
                }
            }
        }
        compose.waitUntil(UI_TIMEOUT_MS) {
            compose.onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().size == 3
        }
        compose.onNodeWithText(localized.getString(R.string.business_picker_title)).assertExists()
        compose.onNodeWithText(localized.getString(R.string.business_switcher_create)).assertExists()
        val rowBottom =
            compose
                .onAllNodesWithTag(BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .maxOf { it.boundsInRoot.bottom }
        val createTop =
            compose
                .onNodeWithTag(CREATE_BUSINESS_ROW_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertThat(createTop).isAtLeast(rowBottom)
        screenshot("picker-light")
        dark = true
        screenshot("picker-dark")
    }
}

class PickBusinessScreenEnDeviceTest : PickBusinessScreenDeviceTest("en")

class PickBusinessScreenHiDeviceTest : PickBusinessScreenDeviceTest("hi")

class PickBusinessScreenHiLatnDeviceTest : PickBusinessScreenDeviceTest("hi-Latn")
