package com.itsluminous.samaroh.feature.booking.ui.calendar

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.data.navigation.BookingExpenseDraftHolder
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.BookingPermissions
import com.itsluminous.samaroh.core.model.BookingStatus
import com.itsluminous.samaroh.core.model.BusinessMember
import com.itsluminous.samaroh.core.model.DateBlock
import com.itsluminous.samaroh.core.model.EventTypeKind
import com.itsluminous.samaroh.core.model.ExpenseDirection
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.model.PaymentMethod
import com.itsluminous.samaroh.core.model.PaymentReminder
import com.itsluminous.samaroh.core.model.ReminderStatus
import com.itsluminous.samaroh.core.testing.Fixtures
import com.itsluminous.samaroh.core.testing.MainDispatcherRule
import com.itsluminous.samaroh.feature.booking.FakeActiveBusinessProvider
import com.itsluminous.samaroh.feature.booking.FakeActiveBusinessSelector
import com.itsluminous.samaroh.feature.booking.FakeActorProvider
import com.itsluminous.samaroh.feature.booking.FakeBookingCalendarPrefs
import com.itsluminous.samaroh.feature.booking.FakeBookingColorCatalog
import com.itsluminous.samaroh.feature.booking.FakeBookingRepository
import com.itsluminous.samaroh.feature.booking.FakeEventTypeCatalog
import com.itsluminous.samaroh.feature.booking.FakeEventTypeRepository
import com.itsluminous.samaroh.feature.booking.FakeExpensesRepository
import com.itsluminous.samaroh.feature.booking.FakeInvoiceGenerator
import com.itsluminous.samaroh.feature.booking.FakeMemberRepository
import com.itsluminous.samaroh.feature.booking.domain.BookingActor
import com.itsluminous.samaroh.feature.booking.presetFixture
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLink
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLinkHolder
import com.itsluminous.samaroh.feature.booking.seededPresetFixtures
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

/**
 * Calendar ViewModel behavior (§4.1): month summary, payment recording (+ reminder
 * chaining), cancellation, tap routing, invoice wiring.
 */
class BookingCalendarViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    // Fixtures.NOW = 2026-08-25T09:00Z → "today" is 2026-08-25 in UTC.
    private val clock: Clock = Clock.fixed(Fixtures.NOW, ZoneOffset.UTC)
    private val today: LocalDate = LocalDate.of(2026, 8, 25)

    private val repository = FakeBookingRepository()
    private val activeBusiness = FakeActiveBusinessProvider(Fixtures.business())
    private val businessSelector = FakeActiveBusinessSelector(listOf(Fixtures.business()))
    private val memberRepository = FakeMemberRepository()
    private val eventTypeRepository = FakeEventTypeRepository(seededPresetFixtures())
    private val invoiceGenerator = FakeInvoiceGenerator()
    private val calendarPrefs = FakeBookingCalendarPrefs()
    private val deepLinks = BookingDeepLinkHolder()
    private val expenseDrafts = BookingExpenseDraftHolder()
    private val expensesRepository = FakeExpensesRepository()

    private fun viewModel(actorProvider: FakeActorProvider = FakeActorProvider()) =
        BookingCalendarViewModel(
            bookingRepository = repository,
            activeBusinessProvider = activeBusiness,
            businessSelector = businessSelector,
            memberRepository = memberRepository,
            actorProvider = actorProvider,
            invoiceGenerator = invoiceGenerator,
            eventTypeRepository = eventTypeRepository,
            eventTypesProvider = FakeEventTypeCatalog(),
            bookingColorsProvider = FakeBookingColorCatalog(),
            calendarPrefs = calendarPrefs,
            clock = clock,
            deepLinks = deepLinks,
            expenseDrafts = expenseDrafts,
            expensesRepository = expensesRepository,
        )

    private fun pendingReminder(
        bookingId: String,
        remindOn: LocalDate = today,
        duePaise: Long = 1_50_000_00L,
    ) = PaymentReminder(
        id = "reminder-$bookingId",
        bookingId = bookingId,
        businessId = Fixtures.BUSINESS_ID,
        remindOn = remindOn,
        status = ReminderStatus.PENDING,
        amountDueSnapshotPaise = duePaise,
        createdAt = Fixtures.NOW,
        updatedAt = Fixtures.NOW,
    )

    @Test
    fun `month summary sums received and pending over the shown month`() =
        runTest {
            // Booking in the current month (Aug 2026): total ₹2,00,000, paid ₹50,000.
            val booking = Fixtures.booking(startDate = LocalDate.of(2026, 8, 28))
            repository.bookings.value = listOf(booking)
            repository.payments.value = listOf(Fixtures.payment(booking.id, amountPaise = 50_000_00L))

            viewModel().uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null }
                assertThat(state.receivedPaise).isEqualTo(50_000_00L)
                assertThat(state.pendingPaise).isEqualTo(1_50_000_00L)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `cancelled bookings do not count toward the summary but stay in the agenda`() =
        runTest {
            val cancelled =
                Fixtures.booking(startDate = LocalDate.of(2026, 8, 28), status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            viewModel().uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null }
                assertThat(state.receivedPaise).isEqualTo(0L)
                assertThat(state.pendingPaise).isEqualTo(0L)
                assertThat(state.agenda.map { it.booking.id }).containsExactly(cancelled.id)
                assertThat(
                    state.grid!!
                        .weeks
                        .flatMap { it.days }
                        .flatMap { it.eventIcons },
                ).isEmpty()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `recordPayment appends an immutable payment row`() =
        runTest {
            val booking = Fixtures.booking(startDate = today)
            repository.bookings.value = listOf(booking)
            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.recordPayment(booking.id, 25_000_00L, today, PaymentMethod.UPI, notes = "part")

                assertThat(repository.payments.value).hasSize(1)
                val payment = repository.payments.value.single()
                assertThat(payment.amountPaise).isEqualTo(25_000_00L)
                assertThat(payment.method).isEqualTo(PaymentMethod.UPI)
                assertThat(payment.bookingId).isEqualTo(booking.id)
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- ADR-105: delete payment ----

    @Test
    fun `deletePayment tombstones the row, recomputes due on the open card and confirms`() =
        runTest {
            val booking = Fixtures.booking(startDate = today) // total ₹2,00,000
            repository.bookings.value = listOf(booking)
            val keep = Fixtures.payment(booking.id, id = "p-keep", amountPaise = 50_000_00L)
            val wrong = Fixtures.payment(booking.id, id = "p-wrong", amountPaise = 1_50_000_00L)
            repository.payments.value = listOf(keep, wrong)
            val vm = viewModel()
            vm.openBooking(booking.id)

            vm.detail.test {
                val before = awaitItemMatching { it != null && it.payments.size == 2 }!!
                assertThat(before.duePaise).isEqualTo(0L) // fully paid

                vm.eventFlow.test {
                    vm.deletePayment(wrong)
                    assertThat(awaitItem()).isEqualTo(BookingEvent.PaymentDeleted)
                    cancelAndIgnoreRemainingEvents()
                }

                val after = awaitItemMatching { it != null && it.payments.size == 1 }!!
                assertThat(after.payments.single().id).isEqualTo("p-keep")
                assertThat(after.paidPaise).isEqualTo(50_000_00L)
                assertThat(after.duePaise).isEqualTo(1_50_000_00L) // due restored
                cancelAndIgnoreRemainingEvents()
            }
            // Sync op shape: ONE tombstone for exactly the chosen row; the row survives as a
            // deleted_at tombstone (soft delete), never vanishes from the store.
            assertThat(repository.deletedPaymentIds).containsExactly("p-wrong")
            assertThat(
                repository.payments.value
                    .first { it.id == "p-wrong" }
                    .deletedAt,
            ).isNotNull()
            assertThat(
                repository.payments.value
                    .first { it.id == "p-keep" }
                    .deletedAt,
            ).isNull()
        }

    @Test
    fun `deletePayment is refused without record_payment`() =
        runTest {
            val booking = Fixtures.booking(startDate = today)
            repository.bookings.value = listOf(booking)
            val payment = Fixtures.payment(booking.id, id = "p1")
            repository.payments.value = listOf(payment)
            val viewer = FakeActorProvider()
            viewer.actor =
                viewer.actor.copy(
                    isOwner = false,
                    permissions = viewer.actor.permissions.copy(recordPayment = false, edit = true, delete = true),
                )
            val vm = viewModel(viewer)
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }
                vm.eventFlow.test {
                    vm.deletePayment(payment)
                    expectNoEvents()
                    cancelAndIgnoreRemainingEvents()
                }
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(repository.deletedPaymentIds).isEmpty()
            assertThat(
                repository.payments.value
                    .single()
                    .deletedAt,
            ).isNull()
        }

    @Test
    fun `deletePayment with record_payment but not owner is allowed`() =
        runTest {
            val booking = Fixtures.booking(startDate = today)
            repository.bookings.value = listOf(booking)
            val payment = Fixtures.payment(booking.id, id = "p1")
            repository.payments.value = listOf(payment)
            val member = FakeActorProvider()
            member.actor =
                member.actor.copy(
                    isOwner = false,
                    permissions = member.actor.permissions.copy(recordPayment = true, edit = false, delete = false),
                )
            val vm = viewModel(member)
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }
                vm.eventFlow.test {
                    vm.deletePayment(payment)
                    assertThat(awaitItem()).isEqualTo(BookingEvent.PaymentDeleted)
                    cancelAndIgnoreRemainingEvents()
                }
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(repository.deletedPaymentIds).containsExactly("p1")
        }

    @Test
    fun `deletePayment ignores cancelled bookings and already-deleted rows`() =
        runTest {
            val cancelled = Fixtures.booking(startDate = today, status = BookingStatus.CANCELLED)
            val live = Fixtures.booking(startDate = today.plusDays(1))
            repository.bookings.value = listOf(cancelled, live)
            val onCancelled = Fixtures.payment(cancelled.id, id = "p-cancelled")
            val gone = Fixtures.payment(live.id, id = "p-gone").copy(deletedAt = Fixtures.NOW)
            repository.payments.value = listOf(onCancelled, gone)
            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }
                vm.eventFlow.test {
                    vm.deletePayment(onCancelled)
                    vm.deletePayment(gone)
                    expectNoEvents()
                    cancelAndIgnoreRemainingEvents()
                }
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(repository.deletedPaymentIds).isEmpty()
        }

    @Test
    fun `partial payment answering a reminder confirms it and chains plus 7 days`() =
        runTest {
            val booking = Fixtures.booking(startDate = today.minusDays(5), endDate = today.minusDays(2))
            repository.bookings.value = listOf(booking)
            val reminder = pendingReminder(booking.id)
            repository.reminders.value = listOf(reminder)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.recordPayment(booking.id, 50_000_00L, today, PaymentMethod.CASH, null, answeringReminderId = reminder.id)

                val reminders = repository.reminders.value
                val answered = reminders.first { it.id == reminder.id }
                assertThat(answered.status).isEqualTo(ReminderStatus.CONFIRMED)
                val next = reminders.first { it.id != reminder.id }
                assertThat(next.status).isEqualTo(ReminderStatus.PENDING)
                assertThat(next.remindOn).isEqualTo(today.plusDays(7))
                assertThat(next.amountDueSnapshotPaise).isEqualTo(1_50_000_00L) // 2,00,000 − 50,000
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `full payment confirms all pending reminders without chaining`() =
        runTest {
            val booking = Fixtures.booking(startDate = today.minusDays(5), endDate = today.minusDays(2))
            repository.bookings.value = listOf(booking)
            repository.reminders.value = listOf(pendingReminder(booking.id))

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.recordPayment(booking.id, booking.totalAmountPaise, today, PaymentMethod.CASH, null)

                val reminders = repository.reminders.value
                assertThat(reminders).hasSize(1)
                assertThat(reminders.single().status).isEqualTo(ReminderStatus.CONFIRMED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `cancelBooking releases the date and dismisses pending reminders`() =
        runTest {
            val booking = Fixtures.booking(startDate = today.minusDays(5), endDate = today.minusDays(2))
            repository.bookings.value = listOf(booking)
            repository.reminders.value = listOf(pendingReminder(booking.id))

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.cancelBooking(booking.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .status,
                ).isEqualTo(BookingStatus.CANCELLED)
                assertThat(
                    repository.bookings.value
                        .single()
                        .updatedBy,
                ).isEqualTo("test-user")
                assertThat(
                    repository.reminders.value
                        .single()
                        .status,
                ).isEqualTo(ReminderStatus.DISMISSED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `confirmFullPayment records the outstanding due dated today`() =
        runTest {
            val booking = Fixtures.booking(startDate = today.minusDays(5), endDate = today.minusDays(2))
            repository.bookings.value = listOf(booking)
            val earlier = Fixtures.payment(booking.id, amountPaise = 50_000_00L)
            repository.payments.value = listOf(earlier)
            val reminder = pendingReminder(booking.id)
            repository.reminders.value = listOf(reminder)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.confirmFullPayment(PendingConfirmationUi(reminder, booking))

                assertThat(repository.payments.value.sumOf { it.amountPaise }).isEqualTo(booking.totalAmountPaise)
                assertThat(
                    repository.reminders.value
                        .single()
                        .status,
                ).isEqualTo(ReminderStatus.CONFIRMED)
                val recorded = repository.payments.value.single { it.id != earlier.id }
                assertThat(recorded.paidOn).isEqualTo(today)
                assertThat(recorded.amountPaise).isEqualTo(1_50_000_00L)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `day tap routes to bookings block or add form`() =
        runTest {
            val bookedDate = LocalDate.of(2026, 8, 28)
            val multiDate = LocalDate.of(2026, 8, 29)
            val blockedDate = LocalDate.of(2026, 8, 30)
            val booking = Fixtures.booking(startDate = bookedDate)
            val multiA = Fixtures.booking(startDate = multiDate)
            val multiB = Fixtures.booking(startDate = multiDate)
            repository.bookings.value = listOf(booking, multiA, multiB)
            repository.blocks.value =
                listOf(
                    DateBlock(
                        id = "block-1",
                        businessId = Fixtures.BUSINESS_ID,
                        startDate = blockedDate,
                        endDate = blockedDate,
                        reason = null,
                        createdBy = Fixtures.USER_ID,
                        createdAt = Fixtures.NOW,
                        updatedAt = Fixtures.NOW,
                    ),
                )

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.bookings.size == 3 && it.blocks.isNotEmpty() }

                // A SINGLE booking still routes to the day sheet (never straight to the
                // card): the sheet carries the tapped date for its Add-new-event row.
                assertThat(vm.onDayTapped(bookedDate))
                    .isEqualTo(DayTapResult.ShowBookings(bookedDate, listOf(booking.id)))
                // Several bookings → the same sheet listing all of them.
                val multi = vm.onDayTapped(multiDate)
                assertThat(multi).isInstanceOf(DayTapResult.ShowBookings::class.java)
                assertThat((multi as DayTapResult.ShowBookings).date).isEqualTo(multiDate)
                assertThat(multi.bookingIds).containsExactly(multiA.id, multiB.id)
                assertThat(vm.onDayTapped(blockedDate)).isInstanceOf(DayTapResult.ShowBlock::class.java)
                // Empty date → Add form prefilled with the tapped date as start AND end (§4.1).
                assertThat(vm.onDayTapped(LocalDate.of(2026, 8, 20)))
                    .isEqualTo(DayTapResult.AddBooking(LocalDate.of(2026, 8, 20)))
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `invoice actions call the frozen InvoiceGenerator contract`() =
        runTest {
            val booking = Fixtures.booking(startDate = today)
            repository.bookings.value = listOf(booking)
            val vm = viewModel()

            vm.eventFlow.test {
                vm.shareInvoicePdf(booking.id)
                assertThat(awaitItem()).isEqualTo(BookingEvent.SharePdf("/tmp/invoice-test.pdf"))

                vm.shareInvoiceText(booking.id)
                assertThat(awaitItem()).isEqualTo(BookingEvent.ShareText("invoice-text"))

                invoiceGenerator.pdfResult = Result.failure(IllegalStateException())
                vm.shareInvoicePdf(booking.id)
                assertThat(awaitItem()).isEqualTo(BookingEvent.InvoiceFailed)
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(invoiceGenerator.pdfRequests).containsExactly(booking.id, booking.id)
            assertThat(invoiceGenerator.textRequests).containsExactly(booking.id)
        }

    @Test
    fun `icon watermark alpha follows the settings preference reactively`() =
        runTest {
            viewModel().iconWatermarkAlpha.test {
                assertThat(awaitItem()).isEqualTo(0.45f)

                calendarPrefs.alpha.value = 0.8f
                assertThat(awaitItem()).isEqualTo(0.8f)

                calendarPrefs.alpha.value = 0.2f
                assertThat(awaitItem()).isEqualTo(0.2f)
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- events (full agenda) view ----

    @Test
    fun `events view toggle persists through the calendar prefs`() =
        runTest {
            val vm = viewModel()
            vm.eventsView.test {
                assertThat(awaitItem()).isFalse()

                vm.setEventsView(true)
                assertThat(awaitItem()).isTrue()
                assertThat(calendarPrefs.eventsViewState.value).isTrue()

                vm.setEventsView(false)
                assertThat(awaitItem()).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `events agenda groups the window by date and flags older bookings`() =
        runTest {
            // Inside the initial window (Jun–Dec 2026 around today 2026-08-25)...
            val todayBooking = Fixtures.booking(id = "b-today", startDate = today)
            val nextMonth = Fixtures.booking(id = "b-next", startDate = LocalDate.of(2026, 9, 10))
            // ...and one far in the past, outside it.
            val old = Fixtures.booking(id = "b-old", startDate = LocalDate.of(2026, 1, 15))
            repository.bookings.value = listOf(nextMonth, todayBooking, old)
            calendarPrefs.eventsViewState.value = true

            val vm = viewModel()
            vm.eventsAgenda.test {
                val state = awaitItemMatching { it.loaded && it.days.isNotEmpty() }
                assertThat(state.days.map { it.date }).containsExactly(today, LocalDate.of(2026, 9, 10)).inOrder()
                assertThat(state.hasMorePast).isTrue()
                assertThat(state.hasMoreFuture).isFalse()

                // Nearing the top edge loads the older window until the oldest booking is in.
                vm.loadOlderEvents()
                val expanded = awaitItemMatching { it.days.size == 3 }
                assertThat(
                    expanded.days
                        .first()
                        .bookings
                        .single()
                        .id,
                ).isEqualTo("b-old")
                assertThat(expanded.hasMorePast).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `booking card opens from events view for bookings outside the shown month`() =
        runTest {
            val far = Fixtures.booking(id = "b-far", startDate = LocalDate.of(2026, 11, 20))
            repository.bookings.value = listOf(far)

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-far")
                assertThat(awaitItemMatching { it != null }?.booking?.id).isEqualTo("b-far")
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- audit line (ADR-039 fix): creator resolved from created_by, never the viewer ----

    @Test
    fun `audit line resolves the CREATOR's member name, not the current actor`() =
        runTest {
            // Booking created by a non-owner member; the current actor is someone else.
            val booking = Fixtures.booking(id = "b-audit", startDate = LocalDate.of(2026, 8, 28))
            repository.bookings.value = listOf(booking.copy(createdBy = "creator-uid"))
            memberRepository.members.value =
                listOf(
                    BusinessMember(
                        id = "m-creator",
                        businessId = Fixtures.BUSINESS_ID,
                        invitedEmail = "creator@example.com",
                        userId = "creator-uid",
                        displayName = "fixture-creator",
                        status = MemberStatus.ACTIVE,
                        createdAt = Fixtures.NOW,
                        updatedAt = Fixtures.NOW,
                    ),
                )

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-audit")
                val detail = awaitItemMatching { it != null }
                assertThat(detail?.creatorName).isEqualTo("fixture-creator")
                // Regression guard: the old code showed the CURRENT actor's name here.
                assertThat(detail?.creatorName).isNotEqualTo("test-owner")
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `audit line falls back to the business owner name for owner-created bookings`() =
        runTest {
            // Fixtures.booking().createdBy == the business owner, who has NO member row.
            val booking = Fixtures.booking(id = "b-owner", startDate = LocalDate.of(2026, 8, 28))
            repository.bookings.value = listOf(booking)

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-owner")
                assertThat(awaitItemMatching { it != null }?.creatorName).isEqualTo("fixture-owner")
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `audit line creator is null when the creator is unknown locally`() =
        runTest {
            val booking = Fixtures.booking(id = "b-unknown", startDate = LocalDate.of(2026, 8, 28))
            repository.bookings.value = listOf(booking.copy(createdBy = "gone-uid"))

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-unknown")
                val detail = awaitItemMatching { it != null }
                // Null → the UI shows the localized "a member" fallback.
                assertThat(detail?.creatorName).isNull()
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- marker bookings carry no payment surface (ADR-041/ADR-044) ----

    private fun withMarkerPreset() {
        eventTypeRepository.presetsFlow.value =
            seededPresetFixtures() + presetFixture("Lagan", icon = "\uD83C\uDF1F", sortOrder = 9, kind = EventTypeKind.MARKER)
    }

    @Test
    fun `marker bookings are excluded from the month summary`() =
        runTest {
            withMarkerPreset()
            val real = Fixtures.booking(id = "b-real", startDate = LocalDate.of(2026, 8, 28))
            // Edge-case marker WITH money (older client / preset flipped later): still excluded.
            val marker =
                Fixtures.booking(
                    id = "b-marker",
                    startDate = LocalDate.of(2026, 8, 20),
                    eventType = "Lagan",
                    totalAmountPaise = 1_00_000_00L,
                )
            repository.bookings.value = listOf(real, marker)
            repository.payments.value =
                listOf(
                    Fixtures.payment(real.id, amountPaise = 50_000_00L),
                    Fixtures.payment(marker.id, amountPaise = 10_000_00L),
                )

            viewModel().uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null }
                // Only the real booking counts: received ₹50,000, pending ₹1,50,000.
                assertThat(state.receivedPaise).isEqualTo(50_000_00L)
                assertThat(state.pendingPaise).isEqualTo(1_50_000_00L)
                // The marker still shows in the agenda — it IS an event.
                assertThat(state.agenda.map { it.booking.id }).containsExactly(real.id, marker.id)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `booking card detail flags marker bookings`() =
        runTest {
            withMarkerPreset()
            val marker = Fixtures.booking(id = "b-marker", startDate = LocalDate.of(2026, 8, 28), eventType = "Lagan")
            val real = Fixtures.booking(id = "b-real", startDate = LocalDate.of(2026, 8, 29))
            repository.bookings.value = listOf(marker, real)

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-marker")
                // Interim emissions may resolve against a not-yet-loaded preset list —
                // await the eventual marker-flagged detail (turbine times out otherwise).
                assertThat(awaitItemMatching { it != null && it.isMarker }?.booking?.id).isEqualTo("b-marker")
                vm.openBooking("b-real")
                assertThat(awaitItemMatching { it != null && it.booking.id == "b-real" }?.isMarker).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `pending payment confirmations skip marker bookings`() =
        runTest {
            withMarkerPreset()
            val marker =
                Fixtures.booking(
                    id = "b-marker",
                    startDate = LocalDate.of(2026, 8, 20),
                    eventType = "Lagan",
                    totalAmountPaise = 1_00_000_00L,
                )
            repository.bookings.value = listOf(marker)
            repository.reminders.value = listOf(pendingReminder(marker.id))

            viewModel().uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null }
                assertThat(state.pendingConfirmations).isEmpty()
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- pending-confirmations card follows the ADR-097 payment-reminder rule ----

    private fun memberActor(permissions: BookingPermissions) =
        FakeActorProvider(BookingActor(userId = "member-user", displayName = "member", isOwner = false, permissions = permissions))

    private fun seedDuePaymentReminder(): Pair<Booking, PaymentReminder> {
        val booking = Fixtures.booking(startDate = today.minusDays(5), endDate = today.minusDays(2))
        repository.bookings.value = listOf(booking)
        val reminder = pendingReminder(booking.id)
        repository.reminders.value = listOf(reminder)
        return booking to reminder
    }

    @Test
    fun `card shows no payment rows for record_payment WITHOUT view_amounts`() =
        runTest {
            seedDuePaymentReminder()

            viewModel(memberActor(BookingPermissions(view = true, recordPayment = true, viewAmounts = false))).uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null && it.actor != null }
                assertThat(state.pendingConfirmations).isEmpty()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `card shows no payment rows for view_amounts WITHOUT record_payment`() =
        runTest {
            seedDuePaymentReminder()

            viewModel(memberActor(BookingPermissions(view = true, viewAmounts = true))).uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null && it.actor != null }
                assertThat(state.pendingConfirmations).isEmpty()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `card shows payment rows for record_payment AND view_amounts`() =
        runTest {
            val (_, reminder) = seedDuePaymentReminder()

            viewModel(memberActor(BookingPermissions(view = true, recordPayment = true, viewAmounts = true))).uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null && it.actor != null }
                assertThat(state.pendingConfirmations.map { it.reminder.id }).containsExactly(reminder.id)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `card shows payment rows for the owner`() =
        runTest {
            val (_, reminder) = seedDuePaymentReminder()

            viewModel().uiState.test {
                val state = awaitItemMatching { it.loaded && it.grid != null && it.actor != null }
                assertThat(state.pendingConfirmations.map { it.reminder.id }).containsExactly(reminder.id)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `snoozeReminder is a no-op without view_amounts even with record_payment`() =
        runTest {
            val (booking, reminder) = seedDuePaymentReminder()
            val vm = viewModel(memberActor(BookingPermissions(view = true, recordPayment = true, viewAmounts = false)))
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.snoozeReminder(PendingConfirmationUi(reminder, booking))

                assertThat(
                    repository.reminders.value
                        .single()
                        .status,
                ).isEqualTo(ReminderStatus.PENDING)
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- cancelled-card restore + permanent delete (ADR-054) ----

    private fun nonPrivilegedActor(
        edit: Boolean = false,
        delete: Boolean = false,
    ) = FakeActorProvider(
        BookingActor(
            userId = "member-user",
            displayName = "member",
            isOwner = false,
            permissions = BookingPermissions(view = true, edit = edit, delete = delete),
        ),
    )

    @Test
    fun `restore returns a cancelled booking to CONFIRMED`() =
        runTest {
            val cancelled = Fixtures.booking(startDate = today.plusDays(3), status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)

                val restored = repository.bookings.value.single()
                assertThat(restored.status).isEqualTo(BookingStatus.CONFIRMED)
                assertThat(restored.updatedBy).isEqualTo("test-user")
                assertThat(vm.restoreConflict.value).isNull()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `restore onto a date with other bookings warns first and restores on confirm`() =
        runTest {
            val cancelled = Fixtures.booking(startDate = today.plusDays(3), status = BookingStatus.CANCELLED)
            val other = Fixtures.booking(startDate = today.plusDays(3))
            repository.bookings.value = listOf(cancelled, other)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)

                // Non-blocking warning surfaced; nothing mutated yet.
                assertThat(vm.restoreConflict.value).isEqualTo(RestoreConflict(cancelled.id, 1))
                assertThat(
                    repository.bookings.value
                        .first { it.id == cancelled.id }
                        .status,
                ).isEqualTo(BookingStatus.CANCELLED)

                vm.confirmRestore()

                assertThat(vm.restoreConflict.value).isNull()
                assertThat(
                    repository.bookings.value
                        .first { it.id == cancelled.id }
                        .status,
                ).isEqualTo(BookingStatus.CONFIRMED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `dismissing the restore conflict warning leaves the booking cancelled`() =
        runTest {
            val cancelled = Fixtures.booking(startDate = today.plusDays(3), status = BookingStatus.CANCELLED)
            repository.bookings.value =
                listOf(
                    cancelled,
                    Fixtures.booking(startDate = today.plusDays(3)),
                    Fixtures.booking(startDate = today.plusDays(3)),
                )

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)
                assertThat(vm.restoreConflict.value?.count).isEqualTo(2)

                vm.dismissRestoreConflict()

                assertThat(vm.restoreConflict.value).isNull()
                assertThat(
                    repository.bookings.value
                        .first { it.id == cancelled.id }
                        .status,
                ).isEqualTo(BookingStatus.CANCELLED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `restore conflict counts the max per-day overlap across the whole range`() =
        runTest {
            val cancelled =
                Fixtures.booking(
                    startDate = today.plusDays(1),
                    endDate = today.plusDays(3),
                    status = BookingStatus.CANCELLED,
                )
            repository.bookings.value =
                listOf(
                    cancelled,
                    // day+2 carries three live bookings, day+3 one — the max wins.
                    Fixtures.booking(startDate = today.plusDays(2)),
                    Fixtures.booking(startDate = today.plusDays(2)),
                    Fixtures.booking(startDate = today.plusDays(2), endDate = today.plusDays(3)),
                )

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)

                assertThat(vm.restoreConflict.value?.count).isEqualTo(3)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `restoring a cancelled marker never warns (ADR-076)`() =
        runTest {
            eventTypeRepository.presetsFlow.value =
                seededPresetFixtures() + presetFixture("Lagan", icon = "\uD83C\uDF1F", sortOrder = 9, kind = EventTypeKind.MARKER)
            val cancelledMarker =
                Fixtures.booking(startDate = today.plusDays(3), status = BookingStatus.CANCELLED, eventType = "Lagan")
            repository.bookings.value =
                listOf(
                    cancelledMarker,
                    // A real booking sits on the date — a marker restore still never warns.
                    Fixtures.booking(startDate = today.plusDays(3)),
                )

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelledMarker.id)

                assertThat(vm.restoreConflict.value).isNull()
                assertThat(
                    repository.bookings.value
                        .first { it.id == cancelledMarker.id }
                        .status,
                ).isEqualTo(BookingStatus.CONFIRMED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `markers on the restored dates do not count as restore conflicts (ADR-076)`() =
        runTest {
            eventTypeRepository.presetsFlow.value =
                seededPresetFixtures() + presetFixture("Lagan", icon = "\uD83C\uDF1F", sortOrder = 9, kind = EventTypeKind.MARKER)
            val cancelled = Fixtures.booking(startDate = today.plusDays(3), status = BookingStatus.CANCELLED)
            repository.bookings.value =
                listOf(
                    cancelled,
                    // Only a marker shares the date — restore proceeds without a warning.
                    Fixtures.booking(startDate = today.plusDays(3), eventType = "Lagan"),
                )

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)

                assertThat(vm.restoreConflict.value).isNull()
                assertThat(
                    repository.bookings.value
                        .first { it.id == cancelled.id }
                        .status,
                ).isEqualTo(BookingStatus.CONFIRMED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `restore is refused without booking edit permission`() =
        runTest {
            val cancelled = Fixtures.booking(status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            val vm = viewModel(nonPrivilegedActor(edit = false, delete = true))
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(cancelled.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .status,
                ).isEqualTo(BookingStatus.CANCELLED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `restore ignores a booking that is not cancelled`() =
        runTest {
            val active = Fixtures.booking(status = BookingStatus.TENTATIVE)
            repository.bookings.value = listOf(active)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.requestRestore(active.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .status,
                ).isEqualTo(BookingStatus.TENTATIVE)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `permanent delete tombstones a cancelled booking`() =
        runTest {
            val cancelled = Fixtures.booking(status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.deleteBookingPermanently(cancelled.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .deletedAt,
                ).isNotNull()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `permanent delete is refused without booking delete permission`() =
        runTest {
            val cancelled = Fixtures.booking(status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            val vm = viewModel(nonPrivilegedActor(edit = true, delete = false))
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.deleteBookingPermanently(cancelled.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .deletedAt,
                ).isNull()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `permanent delete ignores a booking that is not cancelled`() =
        runTest {
            val active = Fixtures.booking(status = BookingStatus.CONFIRMED)
            repository.bookings.value = listOf(active)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }

                vm.deleteBookingPermanently(active.id)

                assertThat(
                    repository.bookings.value
                        .single()
                        .deletedAt,
                ).isNull()
                cancelAndIgnoreRemainingEvents()
            }
        }

    // ---- record expense from the card (ADR-101) ----

    @Test
    fun `record expense parks the draft in the holder and closes the card without writing`() =
        runTest {
            val booking = Fixtures.booking(id = "b-1", startDate = today)
            repository.bookings.value = listOf(booking)
            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-1")
                assertThat(awaitItemMatching { it != null }?.booking?.id).isEqualTo("b-1")
                val draft =
                    com.itsluminous.samaroh.core.data.navigation.BookingExpenseDraft(
                        bookingId = "b-1",
                        businessId = booking.businessId,
                        eventPartyName = "Wedding - 10-Sep-2026 - fixture-customer",
                        customerPhone = null,
                        defaultNotes = "Wedding · 10 Sep 2026",
                    )
                vm.recordExpense(draft)
                assertThat(awaitItem()).isNull()
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(expenseDrafts.pending.value?.bookingId).isEqualTo("b-1")
            assertThat(repository.bookings.value).containsExactly(booking) // nothing written here
        }

    // ---- Expenses history on the card (ADR-106 §3b) ----

    private fun linkedExpense(
        id: String,
        bookingId: String?,
        date: LocalDate,
        amountPaise: Long,
        direction: ExpenseDirection = ExpenseDirection.PAID,
        createdAt: java.time.Instant = Fixtures.NOW,
    ) = Fixtures
        .expense(partyId = "party-1", id = id, direction = direction, amountPaise = amountPaise, expenseDate = date)
        .copy(bookingId = bookingId, createdAt = createdAt)

    @Test
    fun `card detail carries no expenses when none are linked (section hidden)`() =
        runTest {
            val booking = Fixtures.booking(id = "b-1", startDate = today)
            repository.bookings.value = listOf(booking)
            // An expense against ANOTHER booking, and a plain-ledger one, never show here.
            expensesRepository.expenses.value =
                listOf(linkedExpense("e-other", "b-9", today, 100_00), linkedExpense("e-plain", null, today, 100_00))
            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-1")
                val detail = awaitItemMatching { it != null }!!
                assertThat(detail.expenses).isEmpty()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `card detail lists the booking's live linked expenses newest first and keeps the due unchanged`() =
        runTest {
            val booking = Fixtures.booking(id = "b-1", startDate = today, totalAmountPaise = 10_000_00)
            repository.bookings.value = listOf(booking)
            repository.payments.value = listOf(Fixtures.payment(bookingId = "b-1", amountPaise = 4_000_00))
            val older = linkedExpense("e-older", "b-1", today.minusDays(2), 500_00)
            val sameDayEarlier = linkedExpense("e-same-early", "b-1", today, 200_00, createdAt = Fixtures.NOW.minusSeconds(60))
            val sameDayLater = linkedExpense("e-same-late", "b-1", today, 300_00, direction = ExpenseDirection.RECEIVED)
            val dead = linkedExpense("e-dead", "b-1", today, 9_999_00).copy(deletedAt = Fixtures.NOW)
            expensesRepository.expenses.value = listOf(older, sameDayEarlier, dead, sameDayLater)
            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                vm.openBooking("b-1")
                val detail = awaitItemMatching { it != null && it.expenses.isNotEmpty() }!!
                assertThat(detail.expenses.map { it.id }).containsExactly("e-same-late", "e-same-early", "e-older").inOrder()
                // Informational total: Σpaid − Σreceived; the due ignores expenses entirely.
                assertThat(
                    com.itsluminous.samaroh.feature.booking.domain.BookingExpensesHistory
                        .totalPaise(detail.expenses),
                ).isEqualTo(500_00 + 200_00 - 300_00)
                assertThat(detail.duePaise).isEqualTo(6_000_00)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a member without expenses view gets no expenses on the card, a member with it does`() =
        runTest {
            val booking = Fixtures.booking(id = "b-1", startDate = today)
            repository.bookings.value = listOf(booking)
            expensesRepository.expenses.value = listOf(linkedExpense("e-1", "b-1", today, 500_00))
            val member =
                BookingActor(
                    userId = "member-1",
                    displayName = "Member",
                    isOwner = false,
                    permissions = BookingPermissions(view = true),
                    canViewExpenses = false,
                )

            run {
                val vm = viewModel(FakeActorProvider(member))
                vm.detail.test {
                    assertThat(awaitItem()).isNull()
                    vm.openBooking("b-1")
                    val detail = awaitItemMatching { it != null }!!
                    assertThat(detail.expenses).isEmpty() // hidden, not greyed: the section does not exist
                    cancelAndIgnoreRemainingEvents()
                }
            }
            run {
                val vm = viewModel(FakeActorProvider(member.copy(canViewExpenses = true)))
                vm.detail.test {
                    assertThat(awaitItem()).isNull()
                    vm.openBooking("b-1")
                    val detail = awaitItemMatching { it != null && it.expenses.isNotEmpty() }!!
                    assertThat(detail.expenses.map { it.id }).containsExactly("e-1")
                    cancelAndIgnoreRemainingEvents()
                }
            }
        }

    // ---- reminder deep link (ADR-098): same card as a calendar tap, graceful fallbacks ----

    @Test
    fun `reminder deep link shows the booking's month and opens its card`() =
        runTest {
            val far = Fixtures.booking(id = "b-far", startDate = LocalDate.of(2026, 11, 20))
            repository.bookings.value = listOf(far)

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                deepLinks.set(BookingDeepLink("b-far", Fixtures.BUSINESS_ID))
                assertThat(awaitItemMatching { it != null }?.booking?.id).isEqualTo("b-far")
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(vm.uiState.value.month).isEqualTo(YearMonth.of(2026, 11))
            assertThat(vm.agendaScrollTarget.value).isEqualTo(LocalDate.of(2026, 11, 20))
            // Consumed only once the card content was emitted (a recreated VM would otherwise lose it).
            assertThat(deepLinks.pending.value).isNull()
        }

    @Test
    fun `a link parked before the ViewModel exists is applied by the new instance`() =
        runTest {
            val far = Fixtures.booking(id = "b-far", startDate = LocalDate.of(2026, 11, 20))
            repository.bookings.value = listOf(far)
            deepLinks.set(BookingDeepLink("b-far", Fixtures.BUSINESS_ID))

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItemMatching { it != null }?.booking?.id).isEqualTo("b-far")
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(deepLinks.pending.value).isNull()
        }

    @Test
    fun `reminder deep link opens a cancelled booking's card like the calendar does`() =
        runTest {
            val cancelled = Fixtures.booking(id = "b-c", startDate = LocalDate.of(2026, 8, 30), status = BookingStatus.CANCELLED)
            repository.bookings.value = listOf(cancelled)

            val vm = viewModel()
            vm.detail.test {
                assertThat(awaitItem()).isNull()
                deepLinks.set(BookingDeepLink("b-c", Fixtures.BUSINESS_ID))
                assertThat(awaitItemMatching { it != null }?.booking?.status).isEqualTo(BookingStatus.CANCELLED)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `reminder deep link to a deleted booking lands on its date with no card`() =
        runTest {
            val deleted = Fixtures.booking(id = "b-del", startDate = LocalDate.of(2026, 12, 5)).copy(deletedAt = Fixtures.NOW)
            repository.bookings.value = listOf(deleted)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded }
                deepLinks.set(BookingDeepLink("b-del", Fixtures.BUSINESS_ID))
                assertThat(awaitItemMatching { it.month == YearMonth.of(2026, 12) }.month).isEqualTo(YearMonth.of(2026, 12))
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(vm.detail.value).isNull()
            assertThat(vm.agendaScrollTarget.value).isEqualTo(LocalDate.of(2026, 12, 5))
            assertThat(deepLinks.pending.value).isNull()
        }

    @Test
    fun `reminder for another USABLE business is left pending for the switch, then opens after it`() =
        runTest {
            val other = Fixtures.business(id = "biz-2", name = "Second Hall")
            businessSelector.usable.value = listOf(Fixtures.business(), other).map { BusinessChoice(it, isOwner = true) }
            val foreign = Fixtures.booking(id = "b-x", businessId = "biz-2", startDate = LocalDate.of(2026, 12, 5))
            repository.bookings.value = listOf(foreign)

            val before = viewModel()
            before.uiState.test {
                awaitItemMatching { it.loaded }
                deepLinks.set(BookingDeepLink("b-x", "biz-2"))
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            // Not consumed: the shell switches business (ADR-116) and the new screen applies it.
            assertThat(deepLinks.pending.value).isEqualTo(BookingDeepLink("b-x", "biz-2"))
            assertThat(before.detail.value).isNull()

            // After the switch the reset shell builds a fresh calendar for the new business.
            activeBusiness.active.value = other
            val after = viewModel()
            after.detail.test {
                assertThat(awaitItemMatching { it != null }?.booking?.id).isEqualTo("b-x")
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(deepLinks.pending.value).isNull()
        }

    @Test
    fun `reminder deep link for another business shows nothing`() =
        runTest {
            val foreign = Fixtures.booking(id = "b-x", businessId = "other-business", startDate = LocalDate.of(2026, 12, 5))
            repository.bookings.value = listOf(foreign)

            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded }
                deepLinks.set(BookingDeepLink("b-x", "other-business"))
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(vm.detail.value).isNull()
            assertThat(vm.uiState.value.month).isEqualTo(YearMonth.of(2026, 8))
            assertThat(vm.agendaScrollTarget.value).isNull()
            assertThat(deepLinks.pending.value).isNull()
        }

    @Test
    fun `reminder deep link without booking view permission shows nothing`() =
        runTest {
            val booking = Fixtures.booking(id = "b-1", startDate = LocalDate.of(2026, 12, 5))
            repository.bookings.value = listOf(booking)
            val noView =
                FakeActorProvider(
                    BookingActor(
                        userId = "member",
                        displayName = "Member",
                        isOwner = false,
                        permissions = BookingPermissions(view = false),
                    ),
                )

            val vm = viewModel(noView)
            vm.uiState.test {
                awaitItemMatching { it.loaded && it.actor != null }
                deepLinks.set(BookingDeepLink("b-1", Fixtures.BUSINESS_ID))
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(vm.detail.value).isNull()
            assertThat(vm.uiState.value.month).isEqualTo(YearMonth.of(2026, 8))
        }

    @Test
    fun `reminder deep link to an unknown booking shows nothing`() =
        runTest {
            val vm = viewModel()
            vm.uiState.test {
                awaitItemMatching { it.loaded }
                deepLinks.set(BookingDeepLink("ghost", Fixtures.BUSINESS_ID))
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            assertThat(vm.detail.value).isNull()
        }

    @Test
    fun `reminder deep link grows the events window to cover the booking's date`() =
        runTest {
            // Initial window: Jun 2026 .. Dec 2026 around today (Aug 25); the booking is in Mar 2027.
            val far = Fixtures.booking(id = "b-far", startDate = LocalDate.of(2027, 3, 3))
            repository.bookings.value = listOf(far)
            calendarPrefs.setEventsView(true)

            val vm = viewModel()
            vm.eventsAgenda.test {
                awaitItemMatching { it.loaded }
                deepLinks.set(BookingDeepLink("b-far", Fixtures.BUSINESS_ID))
                val grown = awaitItemMatching { it.window?.to?.isAfter(LocalDate.of(2027, 3, 1)) == true }
                assertThat(grown.days.map { it.date }).contains(LocalDate.of(2027, 3, 3))
                cancelAndIgnoreRemainingEvents()
            }
            vm.onAgendaScrolled()
            assertThat(vm.agendaScrollTarget.value).isNull()
        }
}

/** Awaits until the state stream emits an item satisfying [predicate]. */
private suspend fun <T> app.cash.turbine.TurbineTestContext<T>.awaitItemMatching(predicate: (T) -> Boolean): T {
    while (true) {
        val item = awaitItem()
        if (predicate(item)) return item
    }
}
