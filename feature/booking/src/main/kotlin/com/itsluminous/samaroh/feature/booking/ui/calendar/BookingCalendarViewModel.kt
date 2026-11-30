package com.itsluminous.samaroh.feature.booking.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsluminous.samaroh.core.data.color.BookingColorCatalog
import com.itsluminous.samaroh.core.data.invoice.InvoiceGenerator
import com.itsluminous.samaroh.core.data.navigation.BookingExpenseDraft
import com.itsluminous.samaroh.core.data.navigation.BookingExpenseDraftHolder
import com.itsluminous.samaroh.core.data.repository.BookingRepository
import com.itsluminous.samaroh.core.data.repository.EventTypeRepository
import com.itsluminous.samaroh.core.data.repository.ExpensesRepository
import com.itsluminous.samaroh.core.data.repository.MemberRepository
import com.itsluminous.samaroh.core.data.session.ActiveBusinessProvider
import com.itsluminous.samaroh.core.data.session.ActiveBusinessSelector
import com.itsluminous.samaroh.core.model.Booking
import com.itsluminous.samaroh.core.model.BookingPayment
import com.itsluminous.samaroh.core.model.BookingStatus
import com.itsluminous.samaroh.core.model.Business
import com.itsluminous.samaroh.core.model.DateBlock
import com.itsluminous.samaroh.core.model.EventType
import com.itsluminous.samaroh.core.model.EventTypeKinds
import com.itsluminous.samaroh.core.model.Expense
import com.itsluminous.samaroh.core.model.PaymentMethod
import com.itsluminous.samaroh.core.model.PaymentReminder
import com.itsluminous.samaroh.core.model.ReminderKind
import com.itsluminous.samaroh.core.model.ReminderStatus
import com.itsluminous.samaroh.feature.booking.domain.BookingActor
import com.itsluminous.samaroh.feature.booking.domain.BookingActorProvider
import com.itsluminous.samaroh.feature.booking.domain.BookingColorFallback
import com.itsluminous.samaroh.feature.booking.domain.BookingDeepLinkResolver
import com.itsluminous.samaroh.feature.booking.domain.BookingExpensesHistory
import com.itsluminous.samaroh.feature.booking.domain.CalendarMonthMapper
import com.itsluminous.samaroh.feature.booking.domain.DueCalculator
import com.itsluminous.samaroh.feature.booking.domain.EventTypeCatalog
import com.itsluminous.samaroh.feature.booking.domain.EventsAgenda
import com.itsluminous.samaroh.feature.booking.domain.PaymentReminderPlanner
import com.itsluminous.samaroh.feature.booking.domain.TentativeFollowUpPlanner
import com.itsluminous.samaroh.feature.booking.domain.canReceivePaymentReminders
import com.itsluminous.samaroh.feature.booking.domain.canReceiveUpcomingReminders
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLink
import com.itsluminous.samaroh.feature.booking.reminders.BookingDeepLinkHolder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import javax.inject.Inject

/** What tapping a calendar day should do (§4.1 tap routing). */
sealed interface DayTapResult {
    /**
     * Booked date → the day bottom sheet listing EVERY booking (even a single one)
     * plus an "Add new event" row prefilled with [date].
     */
    data class ShowBookings(
        val date: LocalDate,
        val bookingIds: List<String>,
    ) : DayTapResult

    /** Blocked date → block details sheet. */
    data class ShowBlock(
        val block: DateBlock,
    ) : DayTapResult

    /** Empty date → Add form with start AND end pre-selected to the tapped date. */
    data class AddBooking(
        val date: LocalDate,
    ) : DayTapResult
}

/** Booking card sheet content (§4.1 "one card = customer + event + financials"). */
data class BookingDetail(
    val booking: Booking,
    val payments: List<BookingPayment>,
    val paidPaise: Long,
    val duePaise: Long,
    /**
     * Display name of the booking's CREATOR, resolved from `bookings.created_by` via the
     * member list (owner-name fallback for the business owner). Null when the creator is
     * unknown locally — the UI shows a localized "a member" fallback. Never the current
     * session's name (the audit line must not change with who is looking, ADR-039).
     */
    val creatorName: String? = null,
    /**
     * Whether the booking's type resolves to a MARKER-kind preset (ADR-041/ADR-044):
     * the card then renders NO payment surface — no amounts, no payment history, no
     * record-payment / invoice / payment-reminder actions. A marker has no money.
     */
    val isMarker: Boolean = false,
    /**
     * "Expenses history" rows (ADR-106 §3b): live expenses recorded against THIS booking
     * (`expenses.booking_id`), newest first. Already gated — EMPTY for a member without
     * `expenses.view` (owners always see them) — so the card simply hides the section when
     * the list is empty. Informational: never part of [duePaise].
     */
    val expenses: List<Expense> = emptyList(),
)

data class PendingConfirmationUi(
    val reminder: PaymentReminder,
    val booking: Booking,
)

data class AgendaItem(
    val booking: Booking,
)

data class BookingCalendarUiState(
    val loaded: Boolean = false,
    val business: Business? = null,
    val month: YearMonth,
    val today: LocalDate,
    val grid: CalendarMonthMapper.MonthGrid? = null,
    val bookings: List<Booking> = emptyList(),
    val blocks: List<DateBlock> = emptyList(),
    /** Month summary card: Σ payments of the month's live bookings. */
    val receivedPaise: Long = 0,
    /** Month summary card: Σ outstanding dues of the month's live bookings. */
    val pendingPaise: Long = 0,
    /** Agenda list: the month's bookings including cancelled (struck through). */
    val agenda: List<AgendaItem> = emptyList(),
    /** In-app Pending-confirmations card rows (§4.1 — the reliable reminder path). */
    val pendingConfirmations: List<PendingConfirmationUi> = emptyList(),
    /** Tentative-booking follow-ups due today (ADR-020) — Confirm / Cancel / Snooze. */
    val pendingFollowUps: List<PendingConfirmationUi> = emptyList(),
    val actor: BookingActor? = null,
)

/**
 * Pending non-blocking restore warning (ADR-054): the cancelled booking's dates now
 * carry [count] other live bookings; the user may still restore (never blocked).
 */
data class RestoreConflict(
    val bookingId: String,
    val count: Int,
)

/** One-shot UI events (toasts / share launches). */
sealed interface BookingEvent {
    data object PaymentRecorded : BookingEvent

    /** A payment was tombstoned and the due recomputed (ADR-105) — snackbar confirmation. */
    data object PaymentDeleted : BookingEvent

    data class SharePdf(
        val path: String,
    ) : BookingEvent

    data class ShareText(
        val text: String,
    ) : BookingEvent

    data object InvoiceFailed : BookingEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BookingCalendarViewModel
    @Inject
    constructor(
        private val bookingRepository: BookingRepository,
        /** The one active-business source every tab shares (ADR-113). */
        activeBusinessProvider: ActiveBusinessProvider,
        /** Usable set (ADR-113): a reminder for another usable business waits for the switch (ADR-116). */
        private val businessSelector: ActiveBusinessSelector,
        private val memberRepository: MemberRepository,
        private val actorProvider: BookingActorProvider,
        private val invoiceGenerator: InvoiceGenerator,
        private val eventTypeRepository: EventTypeRepository,
        val eventTypesProvider: EventTypeCatalog,
        /** Booking colour palette (ADR-030), exposed like [eventTypesProvider] for the UI. */
        val bookingColorsProvider: BookingColorCatalog,
        private val calendarPrefs: BookingCalendarPrefs,
        private val clock: Clock,
        private val deepLinks: BookingDeepLinkHolder,
        private val expenseDrafts: BookingExpenseDraftHolder,
        private val expensesRepository: ExpensesRepository,
    ) : ViewModel() {
        private val month = MutableStateFlow(YearMonth.now(clock))
        private val selectedBookingId = MutableStateFlow<String?>(null)

        /** Pending non-blocking restore-conflict warning (ADR-054), null = no dialog. */
        private val _restoreConflict = MutableStateFlow<RestoreConflict?>(null)
        val restoreConflict: StateFlow<RestoreConflict?> = _restoreConflict

        /** Loaded date window of the events (full agenda) view — grows on edge scroll. */
        private val agendaWindow = MutableStateFlow(EventsAgenda.initialWindow(LocalDate.now(clock)))

        /** One-shot events-view scroll target set by a reminder deep link (ADR-098); the list consumes it. */
        private val _agendaScrollTarget = MutableStateFlow<LocalDate?>(null)
        val agendaScrollTarget: StateFlow<LocalDate?> = _agendaScrollTarget

        fun onAgendaScrolled() {
            _agendaScrollTarget.value = null
        }

        /** Month grid ⇄ events list toggle, persisted per device (DataStore). */
        val eventsView: StateFlow<Boolean> =
            calendarPrefs.eventsView.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

        fun setEventsView(enabled: Boolean) {
            viewModelScope.launch { calendarPrefs.setEventsView(enabled) }
        }

        /** Day-cell icon-watermark opacity — user-configurable in Settings. */
        val iconWatermarkAlpha: StateFlow<Float> =
            calendarPrefs.iconWatermarkAlpha.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                DataStoreBookingCalendarPrefs.DEFAULT_ICON_WATERMARK_ALPHA,
            )

        private val events = Channel<BookingEvent>(Channel.BUFFERED)
        val eventFlow: Flow<BookingEvent> = events.receiveAsFlow()

        /**
         * ONE shared subscription of the active business (ADR-113) for every derived flow and
         * `first()` below. It does not make the downstream combines atomic: right after the
         * active business changes, uiState can briefly pair the new business with the old
         * month data — the switcher (ADR-113 step 5) resets this screen on a switch.
         */
        private val businessFlow: Flow<Business?> =
            activeBusinessProvider.activeBusiness.shareIn(
                viewModelScope,
                // replayExpiration 0: a stopped share never serves a stale business to first().
                SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0),
                replay = 1,
            )

        private val actorFlow: Flow<BookingActor?> =
            businessFlow.map { business -> business?.let { actorProvider.actorFor(it) } }

        /**
         * The business's live event-type presets (ADR-032) — the type-default colour
         * source of the fallback chain (agenda dots, booking card, month cell fill).
         */
        val presets: StateFlow<List<EventType>> =
            businessFlow
                .flatMapLatest { business ->
                    if (business == null) flowOf(emptyList()) else eventTypeRepository.presets(business.id)
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

        private data class MonthData(
            val bookings: List<Booking>,
            val blocks: List<DateBlock>,
            val payments: List<BookingPayment>,
            val reminders: List<PaymentReminder>,
        )

        private val monthData: Flow<Pair<YearMonth, MonthData>?> =
            combine(businessFlow, month) { business, month -> business to month }
                .flatMapLatest { (business, month) ->
                    if (business == null) {
                        flowOf(null)
                    } else {
                        val from = month.atDay(1)
                        val to = month.atEndOfMonth()
                        bookingRepository
                            .bookingsBetween(business.id, from, to)
                            .flatMapLatest { bookings ->
                                combine(
                                    bookingRepository.dateBlocksBetween(business.id, from, to),
                                    bookingRepository.paymentsForBookings(bookings.map { it.id }),
                                    bookingRepository.duePendingReminders(business.id, LocalDate.now(clock)),
                                ) { blocks, payments, reminders ->
                                    month to MonthData(bookings, blocks, payments, reminders)
                                }
                            }
                    }
                }

        val uiState: StateFlow<BookingCalendarUiState> =
            combine(businessFlow, actorFlow, monthData, presets) { business, actor, data, presetRows ->
                val today = LocalDate.now(clock)
                if (business == null || data == null) {
                    BookingCalendarUiState(loaded = true, business = business, month = month.value, today = today, actor = actor)
                } else {
                    val (shownMonth, monthData) = data
                    buildState(business, actor, shownMonth, today, monthData, presetRows)
                }
            }.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                BookingCalendarUiState(month = YearMonth.now(clock), today = LocalDate.now(clock)),
            )

        /** Booking card sheet content, reactive to payment changes. */
        val detail: StateFlow<BookingDetail?> =
            selectedBookingId
                .flatMapLatest { id ->
                    if (id == null) {
                        flowOf(null)
                    } else {
                        combine(
                            // The ACTOR comes from its own flow, not the (possibly still initial)
                            // uiState: the expenses.view gate must hold on the first emission too.
                            combine(uiState.map { state -> state.bookings.firstOrNull { it.id == id } }, actorFlow) { b, a -> b to a },
                            businessFlow,
                            bookingRepository.paymentsForBooking(id),
                            presets,
                            expensesRepository.entriesForBooking(id),
                        ) { (booking, actor), business, payments, presetRows, linkedExpenses ->
                            // Events view opens bookings outside the shown month — fall
                            // back to a direct lookup when the month state lacks the row.
                            (booking ?: bookingRepository.booking(id))?.let {
                                val paid = payments.sumOf { p -> p.amountPaise }
                                BookingDetail(
                                    booking = it,
                                    payments = payments,
                                    paidPaise = paid,
                                    duePaise = DueCalculator.duePaise(it, paid),
                                    creatorName = creatorName(it, business),
                                    isMarker = EventTypeKinds.isMarker(presetRows, it.eventType),
                                    expenses = BookingExpensesHistory.visibleRows(actor, linkedExpenses),
                                )
                            }
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

        /**
         * Audit line (§4.1 ★, ADR-039 fix): resolve the CREATOR's display name from
         * `bookings.created_by` via the member list — never from the current session
         * (the old code showed whoever was looking at the card as its creator). The
         * business owner may have no member row locally, hence the owner-name fallback.
         */
        private suspend fun creatorName(
            booking: Booking,
            business: Business?,
        ): String? =
            memberRepository.memberForUser(booking.businessId, booking.createdBy)?.displayName
                ?: business?.takeIf { it.ownerUserId == booking.createdBy }?.ownerName

        /** Events (full agenda) view state: date-grouped rows of the loaded window. */
        data class EventsAgendaState(
            val loaded: Boolean = false,
            val days: List<EventsAgenda.Day> = emptyList(),
            /** True when bookings exist before/after the loaded window (edge scroll loads them). */
            val hasMorePast: Boolean = false,
            val hasMoreFuture: Boolean = false,
            /** The date window [days] was loaded for — a deep-link scroll waits until it covers its date (ADR-098). */
            val window: EventsAgenda.Window? = null,
        )

        /** Only queried while the events view is active — the month view costs nothing extra. */
        val eventsAgenda: StateFlow<EventsAgendaState> =
            eventsView
                .flatMapLatest { enabled ->
                    if (!enabled) {
                        flowOf(EventsAgendaState())
                    } else {
                        combine(businessFlow, agendaWindow) { business, window -> business to window }
                            .flatMapLatest { (business, window) ->
                                if (business == null) {
                                    flowOf(EventsAgendaState(loaded = true))
                                } else {
                                    bookingRepository
                                        .bookingsBetween(business.id, window.from, window.to)
                                        .map { bookings ->
                                            val bounds = bookingRepository.bookingDateBounds(business.id)
                                            EventsAgendaState(
                                                loaded = true,
                                                days = EventsAgenda.groupByDate(bookings.filter { it.deletedAt == null }),
                                                hasMorePast = EventsAgenda.hasMorePast(window, bounds),
                                                hasMoreFuture = EventsAgenda.hasMoreFuture(window, bounds),
                                                window = window,
                                            )
                                        }
                                }
                            }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EventsAgendaState())

        /** Grows the events window into the past (scroll-to-top trigger); clamped to real data. */
        fun loadOlderEvents() {
            viewModelScope.launch {
                val businessId = businessFlow.first()?.id ?: return@launch
                val bounds = bookingRepository.bookingDateBounds(businessId)
                agendaWindow.update { window -> EventsAgenda.expandPast(window, bounds) ?: window }
            }
        }

        /** Grows the events window into the future (scroll-to-bottom trigger). */
        fun loadNewerEvents() {
            viewModelScope.launch {
                val businessId = businessFlow.first()?.id ?: return@launch
                val bounds = bookingRepository.bookingDateBounds(businessId)
                agendaWindow.update { window -> EventsAgenda.expandFuture(window, bounds) ?: window }
            }
        }

        private suspend fun buildState(
            business: Business,
            actor: BookingActor?,
            shownMonth: YearMonth,
            today: LocalDate,
            data: MonthData,
            presetRows: List<EventType>,
        ): BookingCalendarUiState {
            val live = data.bookings.filter { it.status != BookingStatus.CANCELLED && it.deletedAt == null }
            // Marker bookings (ADR-041/ADR-044) carry no money: they are excluded from
            // the month summary — and, belt-and-braces, from the payment-confirmation
            // card (the reminder engine dismisses their reminders on its next pass).
            val isMarkerBooking = { booking: Booking -> EventTypeKinds.isMarker(presetRows, booking.eventType) }
            val moneyLive = live.filterNot(isMarkerBooking)
            val paymentsByBooking = data.payments.groupBy { it.bookingId }
            val received = moneyLive.sumOf { booking -> paymentsByBooking[booking.id].orEmpty().sumOf { it.amountPaise } }
            val pending =
                moneyLive.sumOf { booking ->
                    DueCalculator.duePaise(booking, paymentsByBooking[booking.id].orEmpty().sumOf { it.amountPaise })
                }
            // Payment rows exist only for someone who may both see and record dues
            // (ADR-097) — same predicate as the engine, so card and notification agree.
            val confirmations =
                data.reminders
                    .filter { it.kind == ReminderKind.PAYMENT && actor?.canReceivePaymentReminders == true }
                    .mapNotNull { reminder ->
                        val booking =
                            data.bookings.firstOrNull { it.id == reminder.bookingId }
                                ?: bookingRepository.booking(reminder.bookingId)
                        booking
                            ?.takeIf { it.status != BookingStatus.CANCELLED && !isMarkerBooking(it) }
                            ?.let { PendingConfirmationUi(reminder, it) }
                    }
            // Follow-ups only surface while the booking is still tentative — a booking
            // confirmed elsewhere drops off immediately (the engine dismisses it later).
            val followUps =
                data.reminders
                    .filter { it.kind == ReminderKind.FOLLOW_UP }
                    .mapNotNull { reminder ->
                        val booking =
                            data.bookings.firstOrNull { it.id == reminder.bookingId }
                                ?: bookingRepository.booking(reminder.bookingId)
                        booking?.takeIf { it.status == BookingStatus.TENTATIVE }?.let { PendingConfirmationUi(reminder, it) }
                    }
            return BookingCalendarUiState(
                loaded = true,
                business = business,
                month = shownMonth,
                today = today,
                grid =
                    CalendarMonthMapper.map(
                        shownMonth,
                        today,
                        data.bookings,
                        data.blocks,
                        // Marker precedence (ADR-041): real bookings own mixed cells.
                        isMarker = { booking -> EventTypeKinds.isMarker(presetRows, booking.eventType) },
                        // Severity order for mixed-colour days (ADR-102): the palette's own order.
                        paletteOrder = bookingColorsProvider.colors.map { it.key },
                    ) { booking ->
                        // Fallback chain (ADR-031/032): explicit colour → preset default → themed.
                        BookingColorFallback.effectiveKey(
                            booking.color,
                            booking.eventType,
                            bookingColorsProvider,
                            presetRows,
                        )
                    },
                bookings = data.bookings,
                blocks = data.blocks,
                receivedPaise = received,
                pendingPaise = pending,
                agenda =
                    data.bookings
                        .filter { it.deletedAt == null }
                        .sortedBy { it.startDate }
                        .map { AgendaItem(it) },
                pendingConfirmations = confirmations,
                pendingFollowUps = followUps,
                actor = actor,
            )
        }

        // ---- calendar navigation ----

        fun nextMonth() = month.update { it.plusMonths(1) }

        fun previousMonth() = month.update { it.minusMonths(1) }

        fun showMonth(target: YearMonth) = month.update { target }

        // ---- tap routing ----

        fun onDayTapped(date: LocalDate): DayTapResult {
            val state = uiState.value
            val booked = CalendarMonthMapper.bookingsOn(state.bookings, date)
            if (booked.isNotEmpty()) return DayTapResult.ShowBookings(date, booked.map { it.id })
            val blocked = CalendarMonthMapper.blocksOn(state.blocks, date)
            if (blocked.isNotEmpty()) return DayTapResult.ShowBlock(blocked.first())
            return DayTapResult.AddBooking(date)
        }

        fun openBooking(id: String) {
            selectedBookingId.value = id
        }

        /**
         * Reminder deep link (ADR-098): land on the booking's start date in whichever view
         * is active (month shown / agenda window grown + scrolled) and open its card —
         * the same card a calendar tap opens. [BookingDeepLinkResolver] decides the
         * fallbacks (unknown or foreign-business booking, no `booking.view` → nothing;
         * deleted → date only; cancelled → card, as the calendar would).
         *
         * The link is CONSUMED only once this ViewModel's own state reflects the landing
         * (card content emitted / month switched): the shell re-creates feature hosts on
         * recomposition, and a ViewModel cleared mid-way must leave the link for its
         * successor to re-apply instead of losing it.
         */
        internal suspend fun openFromReminder(link: BookingDeepLink) {
            val business = businessFlow.first()
            val actor = business?.let { actorProvider.actorFor(it) }
            val landing =
                BookingDeepLinkResolver.resolve(
                    linkBusinessId = link.businessId,
                    activeBusinessId = business?.id,
                    booking = bookingRepository.booking(link.bookingId),
                    canView = actor?.canReceiveUpcomingReminders == true,
                    usableBusinessIds =
                        businessSelector.usableBusinesses
                            .first()
                            .map { it.business.id }
                            .toSet(),
                )
            when (landing) {
                // The shell switches to that business and resets this screen; the Booking
                // screen of the new business applies the still-pending link (ADR-116).
                is BookingDeepLinkResolver.Landing.OtherBusiness -> return
                BookingDeepLinkResolver.Landing.Calendar -> Unit
                is BookingDeepLinkResolver.Landing.Date -> {
                    landOn(landing.date)
                    uiState.first { it.month == YearMonth.from(landing.date) }
                }
                is BookingDeepLinkResolver.Landing.Card -> {
                    landOn(landing.date)
                    selectedBookingId.value = landing.bookingId
                    detail.first { it?.booking?.id == landing.bookingId }
                }
            }
            deepLinks.consume(link)
        }

        private fun landOn(date: LocalDate) {
            month.value = YearMonth.from(date)
            agendaWindow.update { window -> EventsAgenda.windowCovering(window, date) }
            _agendaScrollTarget.value = date
        }

        fun dismissBookingCard() {
            selectedBookingId.value = null
        }

        /**
         * Record expense (ADR-101/ADR-106): hands the pre-fill to the Expenses module through
         * the core:data holder and closes the card. Nothing is written here — the event party
         * is resolved and the row inserted only when the user saves the add-entry form.
         */
        fun recordExpense(draft: BookingExpenseDraft) {
            expenseDrafts.set(draft)
            dismissBookingCard()
        }

        // ---- mutations ----

        /** Cancel booking: status → cancelled, date released; reminders dismissed (§4.1). */
        fun cancelBooking(bookingId: String) {
            viewModelScope.launch {
                val state = uiState.value
                val actor = state.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.delete)) return@launch
                val booking = bookingRepository.booking(bookingId) ?: return@launch
                val now = clock.instant()
                bookingRepository.saveBooking(
                    booking.copy(status = BookingStatus.CANCELLED, updatedBy = actor.userId, updatedAt = now),
                )
                bookingRepository
                    .remindersForBooking(bookingId)
                    .filter { it.status == ReminderStatus.PENDING }
                    .forEach { bookingRepository.saveReminder(it.copy(status = ReminderStatus.DISMISSED, updatedAt = now)) }
                selectedBookingId.value = null
            }
        }

        /**
         * Restore a CANCELLED booking (ADR-054): back to CONFIRMED — the pre-cancellation
         * status is not stored anywhere (cancel overwrites it in place), so Confirmed is
         * the deliberate, documented landing state. Gated on `booking.edit` like every
         * other status mutation. When the booking's dates meanwhile gained other live
         * bookings, a NON-BLOCKING conflict warning surfaces first (same semantics as the
         * add-form's double-booking popup — halls can host multiple events, §4.1);
         * [confirmRestore] proceeds anyway. The saveBooking outbox write re-triggers the
         * calendar push (ADR-046), which re-creates the event deleted at cancel time.
         */
        fun requestRestore(bookingId: String) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.edit)) return@launch
                val booking = bookingRepository.booking(bookingId) ?: return@launch
                if (booking.status != BookingStatus.CANCELLED) return@launch
                val conflicts = restoreConflictCount(booking)
                if (conflicts > 0) {
                    _restoreConflict.value = RestoreConflict(bookingId, conflicts)
                } else {
                    performRestore(bookingId)
                }
            }
        }

        /** "Restore anyway" on the non-blocking conflict warning. */
        fun confirmRestore() {
            val pending = _restoreConflict.value ?: return
            _restoreConflict.value = null
            viewModelScope.launch { performRestore(pending.bookingId) }
        }

        /** "Go back" on the non-blocking conflict warning. */
        fun dismissRestoreConflict() {
            _restoreConflict.value = null
        }

        private suspend fun performRestore(bookingId: String) {
            val actor = uiState.value.actor ?: return
            if (!(actor.isOwner || actor.permissions.edit)) return
            val booking = bookingRepository.booking(bookingId) ?: return
            bookingRepository.saveBooking(
                booking.copy(status = BookingStatus.CONFIRMED, updatedBy = actor.userId, updatedAt = clock.instant()),
            )
            selectedBookingId.value = null
        }

        /**
         * Max per-day count of OTHER live, non-cancelled, NON-MARKER bookings across the
         * restored range (mirrors the form's `conflictCount`, ADR-076). Markers are not
         * occupancy (ADR-041): restoring a cancelled marker never warns, and marker rows
         * on the restored dates never count as conflicts.
         */
        private suspend fun restoreConflictCount(booking: Booking): Int {
            val presets = eventTypeRepository.presets(booking.businessId).first()
            if (EventTypeKinds.isMarker(presets, booking.eventType)) return 0
            val others =
                bookingRepository
                    .bookingsBetween(booking.businessId, booking.startDate, booking.endDate)
                    .first()
                    .filter { other ->
                        // The booking itself is CANCELLED, so the status filter already
                        // excludes it; the id check is a belt against status drift.
                        other.deletedAt == null &&
                            other.status != BookingStatus.CANCELLED &&
                            other.id != booking.id &&
                            !EventTypeKinds.isMarker(presets, other.eventType)
                    }
            var maxCount = 0
            var date = booking.startDate
            while (!date.isAfter(booking.endDate)) {
                maxCount = maxOf(maxCount, others.count { date in it.startDate..it.endDate })
                date = date.plusDays(1)
            }
            return maxCount
        }

        /**
         * Permanently delete a CANCELLED booking (ADR-054): soft-delete tombstone
         * (`deleted_at`) + outbox DELETE push — released from every list, calendar cell
         * and device. Gated on `booking.delete`. The Google Calendar event was already
         * removed at cancel time (ADR-051); the tombstone push keeps the planner's
         * delete-on-vanish branch as a residue backstop.
         */
        fun deleteBookingPermanently(bookingId: String) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.delete)) return@launch
                val booking = bookingRepository.booking(bookingId) ?: return@launch
                if (booking.status != BookingStatus.CANCELLED) return@launch
                bookingRepository.deleteBooking(bookingId)
                selectedBookingId.value = null
            }
        }

        /**
         * Record-payment sheet save (§4.1). When the payment answers a pending reminder,
         * the reminder is confirmed and — if due remains — the next one chains at +7 days.
         */
        fun recordPayment(
            bookingId: String,
            amountPaise: Long,
            paidOn: LocalDate,
            method: PaymentMethod,
            notes: String?,
            answeringReminderId: String? = null,
        ) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.recordPayment)) return@launch
                if (amountPaise <= 0) return@launch
                val booking = bookingRepository.booking(bookingId) ?: return@launch
                val now = clock.instant()
                bookingRepository.recordPayment(
                    BookingPayment(
                        id = UUID.randomUUID().toString(),
                        bookingId = bookingId,
                        businessId = booking.businessId,
                        amountPaise = amountPaise,
                        paidOn = paidOn,
                        method = method,
                        notes = notes?.ifBlank { null },
                        createdBy = actor.userId,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                settleReminderAfterPayment(booking, answeringReminderId)
                events.trySend(BookingEvent.PaymentRecorded)
            }
        }

        /**
         * Delete-payment confirmation (ADR-105). Gated like recording (`booking.record_payment`
         * or owner); the card hides the trash icon otherwise, this is defence in depth. Only
         * live payments of a live, non-cancelled booking go: the repository tombstones the row
         * and queues the DELETE op, every reader recomputes due from the remaining rows, and
         * the next reminder pass re-plans naturally if the booking is unpaid again (the
         * planner only ever looks at PENDING rows, ADR-094/097).
         */
        fun deletePayment(payment: BookingPayment) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.recordPayment)) return@launch
                val booking = bookingRepository.booking(payment.bookingId) ?: return@launch
                if (booking.status == BookingStatus.CANCELLED || booking.deletedAt != null) return@launch
                if (payment.deletedAt != null) return@launch
                bookingRepository.deletePayment(payment.id)
                events.trySend(BookingEvent.PaymentDeleted)
            }
        }

        private suspend fun settleReminderAfterPayment(
            booking: Booking,
            answeringReminderId: String?,
        ) {
            val now = clock.instant()
            val today = LocalDate.now(clock)
            val due = DueCalculator.duePaise(booking, bookingRepository.totalPaidPaise(booking.id))
            val pending =
                bookingRepository
                    .remindersForBooking(booking.id)
                    .filter { it.status == ReminderStatus.PENDING }
            if (pending.isEmpty()) return
            if (due <= 0) {
                pending.forEach { bookingRepository.saveReminder(it.copy(status = ReminderStatus.CONFIRMED, updatedAt = now)) }
                return
            }
            // Partial payment answering a reminder: confirm it and re-remind in 7 days (§4.1).
            val answered = pending.firstOrNull { it.id == answeringReminderId } ?: return
            bookingRepository.saveReminder(answered.copy(status = ReminderStatus.CONFIRMED, updatedAt = now))
            PaymentReminderPlanner
                .nextAfterAction(answered, due, today, { UUID.randomUUID().toString() }, now)
                ?.let { bookingRepository.saveReminder(it) }
        }

        /** "Yes, full" on the in-app pending-confirmations card. */
        fun confirmFullPayment(confirmation: PendingConfirmationUi) {
            viewModelScope.launch {
                val due =
                    DueCalculator.duePaise(
                        confirmation.booking,
                        bookingRepository.totalPaidPaise(confirmation.booking.id),
                    )
                if (due > 0) {
                    recordPayment(
                        bookingId = confirmation.booking.id,
                        amountPaise = due,
                        paidOn = LocalDate.now(clock),
                        method = PaymentMethod.OTHER,
                        notes = null,
                        answeringReminderId = confirmation.reminder.id,
                    )
                } else {
                    bookingRepository.saveReminder(
                        confirmation.reminder.copy(status = ReminderStatus.CONFIRMED, updatedAt = clock.instant()),
                    )
                }
            }
        }

        /** "Not yet" on the in-app pending-confirmations card: snooze + re-remind in 7 days. */
        fun snoozeReminder(confirmation: PendingConfirmationUi) {
            viewModelScope.launch {
                // Same gate as the card itself (ADR-097: record_payment AND view_amounts)
                // — defence in depth (ADR-095).
                val actor = uiState.value.actor ?: return@launch
                if (!actor.canReceivePaymentReminders) return@launch
                val now = clock.instant()
                bookingRepository.saveReminder(confirmation.reminder.copy(status = ReminderStatus.SNOOZED, updatedAt = now))
                val due =
                    DueCalculator.duePaise(
                        confirmation.booking,
                        bookingRepository.totalPaidPaise(confirmation.booking.id),
                    )
                PaymentReminderPlanner
                    .nextAfterAction(confirmation.reminder, due, LocalDate.now(clock), { UUID.randomUUID().toString() }, now)
                    ?.let { bookingRepository.saveReminder(it) }
            }
        }

        // ---- tentative follow-up card actions (ADR-020) ----

        /** "Confirm booking" on a follow-up row: tentative → confirmed, follow-up settled. */
        fun confirmTentativeBooking(followUp: PendingConfirmationUi) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.edit)) return@launch
                val booking = bookingRepository.booking(followUp.booking.id) ?: return@launch
                val now = clock.instant()
                bookingRepository.saveBooking(
                    booking.copy(status = BookingStatus.CONFIRMED, updatedBy = actor.userId, updatedAt = now),
                )
                bookingRepository.saveReminder(followUp.reminder.copy(status = ReminderStatus.CONFIRMED, updatedAt = now))
            }
        }

        /** "Cancel booking" on a follow-up row — same path as the card action (§4.1). */
        fun cancelTentativeBooking(followUp: PendingConfirmationUi) {
            cancelBooking(followUp.booking.id)
        }

        /** "Snooze" on a follow-up row: re-remind in [TentativeFollowUpPlanner.SNOOZE_DAYS]. */
        fun snoozeFollowUp(followUp: PendingConfirmationUi) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.edit)) return@launch
                val now = clock.instant()
                bookingRepository.saveReminder(followUp.reminder.copy(status = ReminderStatus.SNOOZED, updatedAt = now))
                bookingRepository.saveReminder(
                    TentativeFollowUpPlanner.nextAfterSnooze(
                        current = followUp.reminder,
                        today = LocalDate.now(clock),
                        newId = { UUID.randomUUID().toString() },
                        now = now,
                    ),
                )
            }
        }

        // ---- date blocks ----

        fun blockDates(
            start: LocalDate,
            end: LocalDate,
            reason: String?,
        ) {
            viewModelScope.launch {
                val state = uiState.value
                val business = state.business ?: return@launch
                val actor = state.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.edit)) return@launch
                val now = clock.instant()
                bookingRepository.saveDateBlock(
                    DateBlock(
                        id = UUID.randomUUID().toString(),
                        businessId = business.id,
                        startDate = minOf(start, end),
                        endDate = maxOf(start, end),
                        reason = reason?.ifBlank { null },
                        createdBy = actor.userId,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
        }

        fun removeBlock(blockId: String) {
            viewModelScope.launch {
                val actor = uiState.value.actor ?: return@launch
                if (!(actor.isOwner || actor.permissions.edit)) return@launch
                bookingRepository.deleteDateBlock(blockId)
            }
        }

        // ---- invoice (frozen InvoiceGenerator contract, ADR-006) ----

        fun shareInvoicePdf(bookingId: String) {
            viewModelScope.launch {
                invoiceGenerator
                    .generateInvoicePdf(bookingId)
                    .fold(
                        onSuccess = { events.trySend(BookingEvent.SharePdf(it)) },
                        onFailure = { events.trySend(BookingEvent.InvoiceFailed) },
                    )
            }
        }

        fun shareInvoiceText(bookingId: String) {
            viewModelScope.launch {
                runCatching { invoiceGenerator.buildInvoiceText(bookingId) }
                    .fold(
                        onSuccess = { events.trySend(BookingEvent.ShareText(it)) },
                        onFailure = { events.trySend(BookingEvent.InvoiceFailed) },
                    )
            }
        }

        // Reminder deep link collector (ADR-098) — declared last so every property above is
        // initialised before a link already parked in the holder is applied.
        init {
            viewModelScope.launch {
                deepLinks.pending.filterNotNull().collectLatest { link -> openFromReminder(link) }
            }
        }
    }
