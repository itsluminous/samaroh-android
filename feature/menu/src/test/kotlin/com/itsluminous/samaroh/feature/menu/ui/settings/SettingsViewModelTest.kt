package com.itsluminous.samaroh.feature.menu.ui.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.google.backup.BackupFrequency
import com.itsluminous.samaroh.core.google.backup.BackupScheduler
import com.itsluminous.samaroh.core.google.calendar.CalendarSyncScheduler
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.SettingsPermissions
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import com.itsluminous.samaroh.feature.menu.data.SettingsPreferencesDataSource
import com.itsluminous.samaroh.feature.menu.fakes.FakeActiveBusinessProvider
import com.itsluminous.samaroh.feature.menu.fakes.FakeBusinessRepository
import com.itsluminous.samaroh.feature.menu.fakes.FakeGoogleAccountLinker
import com.itsluminous.samaroh.feature.menu.fakes.FakePermissionGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    @get:Rule val dispatcherRule = MainDispatcherRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = Clock.fixed(Instant.parse("2026-08-25T09:00:00Z"), ZoneOffset.UTC)

    private lateinit var storeScope: CoroutineScope
    private lateinit var businessRepository: FakeBusinessRepository
    private lateinit var permissionGuard: FakePermissionGuard
    private lateinit var linker: FakeGoogleAccountLinker
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        storeScope = CoroutineScope(dispatcherRule.dispatcher + Job())
        val dataStore =
            PreferenceDataStoreFactory.create(scope = storeScope) {
                File(context.cacheDir, "settings-vm-${System.nanoTime()}.preferences_pb")
            }
        businessRepository = FakeBusinessRepository(initialBusinesses = listOf(Fixtures.business()))
        permissionGuard = FakePermissionGuard()
        linker = FakeGoogleAccountLinker()
        viewModel =
            SettingsViewModel(
                activeBusinessProvider = FakeActiveBusinessProvider(businessRepository),
                preferences = SettingsPreferencesDataSource(dataStore),
                imageQuality =
                    com.itsluminous.samaroh.core.data.settings
                        .ImageQualityPreferences(dataStore),
                googleAccountLinker = linker,
                permissionGuard = permissionGuard,
                businessRepository = businessRepository,
                backupScheduler = BackupScheduler(context),
                calendarSyncScheduler = CalendarSyncScheduler(context),
                clock = clock,
            )
    }

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    @Test
    fun `backup section is owner-only`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()

            permissionGuard.ownerFlow.value = false
            runCurrent()
            assertThat(viewModel.uiState.value.isOwner).isFalse()

            permissionGuard.ownerFlow.value = true
            runCurrent()
            assertThat(viewModel.uiState.value.isOwner).isTrue()
            collector.cancel()
        }

    @Test
    fun `gcal toggle is gated by gcal_sync plus manage_business, or ownership`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            assertThat(viewModel.uiState.value.canToggleGcalSync).isFalse()

            // ADR-120: gcal_sync alone cannot write business_settings (RLS needs
            // manage_business), so the toggle stays hidden.
            permissionGuard.permissionsFlow.value =
                MemberPermissions(settings = SettingsPermissions(gcalSync = true))
            runCurrent()
            assertThat(viewModel.uiState.value.canToggleGcalSync).isFalse()

            permissionGuard.permissionsFlow.value =
                MemberPermissions(settings = SettingsPermissions(gcalSync = true, manageBusiness = true))
            runCurrent()
            assertThat(viewModel.uiState.value.canToggleGcalSync).isTrue()

            permissionGuard.permissionsFlow.value = MemberPermissions()
            permissionGuard.ownerFlow.value = true
            runCurrent()
            assertThat(viewModel.uiState.value.canToggleGcalSync).isTrue()
            collector.cancel()
        }

    @Test
    fun `enabling gcal sync persists the business setting`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            permissionGuard.permissionsFlow.value =
                MemberPermissions(settings = SettingsPermissions(gcalSync = true, manageBusiness = true))
            runCurrent()

            viewModel.setGcalSyncEnabled(true)
            runCurrent()

            val saved = businessRepository.settings(Fixtures.BUSINESS_ID).first()
            assertThat(saved?.gcalSyncEnabled).isTrue()
            assertThat(viewModel.showRemoveEventsDialog.value).isFalse()
            collector.cancel()
        }

    @Test
    fun `gcal toggle write is a no-op without the gcal_sync permission`() =
        runTest(dispatcherRule.dispatcher) {
            // ADR-080 defence in depth: the UI hides the toggle; the VM refuses anyway.
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            assertThat(viewModel.uiState.value.canToggleGcalSync).isFalse()

            viewModel.setGcalSyncEnabled(true)
            runCurrent()

            assertThat(businessRepository.settings(Fixtures.BUSINESS_ID).first()).isNull()
            collector.cancel()
        }

    @Test
    fun `disabling gcal sync persists and offers the remove-events option`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            permissionGuard.ownerFlow.value = true
            runCurrent()

            viewModel.setGcalSyncEnabled(true)
            runCurrent()
            viewModel.setGcalSyncEnabled(false)
            runCurrent()

            assertThat(businessRepository.settings(Fixtures.BUSINESS_ID).first()?.gcalSyncEnabled).isFalse()
            assertThat(viewModel.showRemoveEventsDialog.value).isTrue()

            viewModel.onRemoveEventsChoice(removeEvents = false)
            assertThat(viewModel.showRemoveEventsDialog.value).isFalse()
            collector.cancel()
        }

    @Test
    fun `backup frequency defaults to DAILY when no settings row exists`() =
        runTest(dispatcherRule.dispatcher) {
            // ADR-056: fresh state (no business_settings row anywhere yet) shows the
            // Daily chip selected and unknown wire values also fall back to daily.
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()

            assertThat(viewModel.uiState.value.backupFrequency).isEqualTo(BackupFrequency.DAILY)
            assertThat(BackupFrequency.fromWire("weekly")).isEqualTo(BackupFrequency.WEEKLY)
            assertThat(BackupFrequency.fromWire("bogus")).isEqualTo(BackupFrequency.DAILY)
            collector.cancel()
        }

    @Test
    fun `backup frequency persists its wire value`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            permissionGuard.ownerFlow.value = true
            runCurrent()

            viewModel.setBackupFrequency(BackupFrequency.DAILY)
            runCurrent()

            assertThat(businessRepository.settings(Fixtures.BUSINESS_ID).first()?.backupFrequency).isEqualTo("daily")
            assertThat(viewModel.uiState.value.backupFrequency).isEqualTo(BackupFrequency.DAILY)
            collector.cancel()
        }

    @Test
    fun `backup writes are a no-op for non-owners`() =
        runTest(dispatcherRule.dispatcher) {
            // ADR-080 defence in depth: backups are owner-only (§4.4) — even with every
            // settings permission granted, a member's backup write is refused.
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()
            permissionGuard.permissionsFlow.value =
                MemberPermissions(
                    settings = SettingsPermissions(manageBusiness = true, manageMembers = true, gcalSync = true),
                )
            runCurrent()

            viewModel.setBackupFrequency(BackupFrequency.WEEKLY)
            viewModel.backUpNow()
            runCurrent()

            assertThat(businessRepository.settings(Fixtures.BUSINESS_ID).first()).isNull()
            assertThat(viewModel.message.value).isNull()
            collector.cancel()
        }

    @Test
    fun `calendar icon alpha is exposed with its default and persists writes`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()

            assertThat(
                viewModel.uiState.value.device
                    ?.bookingCalendarIconAlpha,
            ).isEqualTo(0.45f)

            viewModel.setBookingCalendarIconAlpha(0.8f)
            runCurrent()
            assertThat(
                viewModel.uiState.value.device
                    ?.bookingCalendarIconAlpha,
            ).isEqualTo(0.8f)
            collector.cancel()
        }

    @Test
    fun `link failure surfaces a localized message`() =
        runTest(dispatcherRule.dispatcher) {
            linker.linkResult =
                Result.failure(
                    com.itsluminous.samaroh.core.google.auth.GoogleLinkException
                        .NotSignedIn(),
                )
            viewModel.linkGoogle(context)
            runCurrent()
            assertThat(viewModel.message.value)
                .isEqualTo(com.itsluminous.samaroh.core.i18n.R.string.settings_google_not_signed_in)

            viewModel.onMessageShown()
            assertThat(viewModel.message.value).isNull()
        }

    @Test
    fun `unexpected link failure surfaces the underlying error detail`() =
        runTest(dispatcherRule.dispatcher) {
            linker.linkResult =
                Result.failure(
                    com.itsluminous.samaroh.core.google.auth.GoogleLinkException
                        .Failed(RuntimeException("[28444] Developer console is not set up correctly")),
                )
            viewModel.linkGoogle(context)
            runCurrent()
            assertThat(viewModel.message.value)
                .isEqualTo(com.itsluminous.samaroh.core.i18n.R.string.settings_google_link_failed)
            assertThat(viewModel.messageDetail.value)
                .isEqualTo("[28444] Developer console is not set up correctly")

            viewModel.onMessageShown()
            assertThat(viewModel.message.value).isNull()
            assertThat(viewModel.messageDetail.value).isNull()
        }

    @Test
    fun `successful link updates state and unlink reverts it`() =
        runTest(dispatcherRule.dispatcher) {
            val collector = launch { viewModel.uiState.collect {} }
            runCurrent()

            viewModel.linkGoogle(context)
            runCurrent()
            assertThat(viewModel.uiState.value.linkState)
                .isInstanceOf(com.itsluminous.samaroh.core.google.auth.GoogleLinkState.Linked::class.java)

            viewModel.unlinkGoogle()
            runCurrent()
            assertThat(viewModel.uiState.value.linkState)
                .isEqualTo(com.itsluminous.samaroh.core.google.auth.GoogleLinkState.NotLinked)
            assertThat(linker.unlinkCalls).isEqualTo(1)
            collector.cancel()
        }
}
