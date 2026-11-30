package com.itsluminous.samaroh.feature.expenses.ledger

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.itsluminous.samaroh.core.data.repository.AttachmentWithLocalState
import com.itsluminous.samaroh.core.designsystem.component.AmountText
import com.itsluminous.samaroh.core.designsystem.component.AmountTone
import com.itsluminous.samaroh.core.designsystem.component.ChipRow
import com.itsluminous.samaroh.core.designsystem.component.EmptyState
import com.itsluminous.samaroh.core.designsystem.component.ExplainableIcon
import com.itsluminous.samaroh.core.designsystem.component.FitButton
import com.itsluminous.samaroh.core.designsystem.component.FitButtonRow
import com.itsluminous.samaroh.core.designsystem.component.ImageViewerDeleteAction
import com.itsluminous.samaroh.core.designsystem.component.ImageViewerDialog
import com.itsluminous.samaroh.core.designsystem.component.MetadataText
import com.itsluminous.samaroh.core.designsystem.component.PermissionGate
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.designsystem.theme.animatedListItem
import com.itsluminous.samaroh.core.i18n.AmountFormatter
import com.itsluminous.samaroh.core.i18n.FormatLocale
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.ExpenseDirection
import com.itsluminous.samaroh.feature.expenses.BusinessRelatedPill
import com.itsluminous.samaroh.feature.expenses.PersonalPartyTag
import com.itsluminous.samaroh.feature.expenses.domain.LedgerRow
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Person ledger (§4.2): newest-first entries, balance-after chips, big gave/got buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyLedgerScreen(
    onBack: () -> Unit,
    onAddEntry: (direction: ExpenseDirection) -> Unit,
    onEditEntry: (direction: ExpenseDirection, expenseId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PartyLedgerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editPartyError by viewModel.editPartyError.collectAsStateWithLifecycle()
    val openingAttachmentId by viewModel.openingAttachmentId.collectAsStateWithLifecycle()
    val showAttachmentLinkPrompt by viewModel.showAttachmentLinkPrompt.collectAsStateWithLifecycle()
    val attachmentLinking by viewModel.attachmentLinking.collectAsStateWithLifecycle()
    val consentIntent by viewModel.consentIntent.collectAsStateWithLifecycle()
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var showEditParty by remember { mutableStateOf(false) }
    var confirmDeleteParty by remember { mutableStateOf(false) }

    /** The tapped IMAGE attachment shown in the full-screen in-app viewer (ADR-052/053). */
    var expandedImage by remember { mutableStateOf<ExpandedAttachmentImage?>(null) }
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val deletedNoticeTemplate = stringResource(R.string.expenses_party_deleted_notice)
    val notAvailableText = stringResource(R.string.expenses_attachment_view_not_available)
    val downloadFailedText = stringResource(R.string.expenses_attachment_view_download_failed)
    val noViewerAppText = stringResource(R.string.expenses_attachment_view_no_viewer_app)
    val linkFailedText = stringResource(R.string.expenses_google_prompt_link_failed)
    val attachmentDeletedText = stringResource(R.string.expenses_attachment_view_deleted)

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                PartyLedgerEvent.PartySaved -> showEditParty = false
                is PartyLedgerEvent.PartyDeleted -> {
                    Toast.makeText(context, deletedNoticeTemplate.format(event.partyName), Toast.LENGTH_SHORT).show()
                    onBack()
                }
                is PartyLedgerEvent.OpenAttachment ->
                    if (event.mimeType.startsWith("image/")) {
                        expandedImage = ExpandedAttachmentImage(event.file, event.attachment)
                    } else if (!openWithExternalApp(context, event.file, event.mimeType)) {
                        snackbarHostState.showSnackbar(noViewerAppText)
                    }
                PartyLedgerEvent.AttachmentDeleted -> {
                    expandedImage = null
                    snackbarHostState.showSnackbar(attachmentDeletedText)
                }
                PartyLedgerEvent.AttachmentUnavailable -> snackbarHostState.showSnackbar(notAvailableText)
                PartyLedgerEvent.AttachmentDownloadFailed -> snackbarHostState.showSnackbar(downloadFailedText)
                PartyLedgerEvent.GoogleLinkFailed -> snackbarHostState.showSnackbar(linkFailedText)
            }
        }
    }

    // Google scope-consent sheet for the link-to-view flow (mirrors the add-entry prompt).
    val consentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                viewModel.completeGoogleConsent(result.data)
            } else {
                viewModel.completeGoogleConsent(null)
            }
        }
    LaunchedEffect(consentIntent) {
        consentIntent?.let { consentLauncher.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        // Personal tag sits on its own row BELOW the name so long names
                        // keep the full width instead of wrapping one word per line.
                        Text(
                            state.party?.name.orEmpty(),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (state.party?.businessRelated == false) {
                            PersonalPartyTag(modifier = Modifier.padding(top = 2.dp))
                        }
                        state.party?.phone?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.expenses_a11y_back),
                        )
                    }
                },
                actions = {
                    if (state.party != null && (state.canEditParty || state.canDeleteParty)) {
                        Box {
                            var menuOpen by remember { mutableStateOf(false) }
                            ExplainableIcon(
                                icon = Icons.Filled.MoreVert,
                                explanationRes = R.string.expenses_party_menu,
                                onClick = { menuOpen = true },
                            )
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (state.canEditParty) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.expenses_party_edit_title)) },
                                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            showEditParty = true
                                        },
                                    )
                                }
                                if (state.canDeleteParty) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.expenses_party_delete_action)) },
                                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            confirmDeleteParty = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            // §3 gate: members without expenses.create never see the entry buttons.
            // FitButtonRow: both labels shrink together to one line at large font sizes (a
            // wrapped label used to be clipped by the fixed 56dp height); min, not fixed, height.
            if (state.canCreateEntries) {
                val moneyOut = SamarohTheme.semanticColors.moneyOut
                val moneyIn = SamarohTheme.semanticColors.moneyIn
                FitButtonRow(
                    modifier = Modifier.padding(16.dp),
                    textStyle = MaterialTheme.typography.titleMedium,
                    spacing = 12.dp,
                    buttonModifier = Modifier.heightIn(min = 56.dp),
                    buttons =
                        listOf(
                            FitButton(stringResource(R.string.expenses_ledger_you_gave_button)) { m, padding, label ->
                                Button(
                                    onClick = { onAddEntry(ExpenseDirection.PAID) },
                                    colors = ButtonDefaults.buttonColors(containerColor = moneyOut),
                                    contentPadding = padding,
                                    modifier = m,
                                ) { label() }
                            },
                            FitButton(stringResource(R.string.expenses_ledger_you_got_button)) { m, padding, label ->
                                Button(
                                    onClick = { onAddEntry(ExpenseDirection.RECEIVED) },
                                    colors = ButtonDefaults.buttonColors(containerColor = moneyIn),
                                    contentPadding = padding,
                                    modifier = m,
                                ) { label() }
                            },
                        ),
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            // Event party (ADR-106 §3): its booking's card is one tap away — the ledger header
            // carries the control once (the app bar's title slot has no room below the phone).
            // Rendered only with booking.view AND a locally resolvable booking (hidden otherwise).
            val partyTarget = state.partyEventTarget
            if (state.canOpenBookings && partyTarget != null) {
                ShowEventChip(
                    onClick = { viewModel.openBooking(partyTarget) },
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp).testTag("ledger_party_show_event"),
                )
            }
            NetBalanceHeader(netBalancePaise = state.netBalancePaise, masked = !state.canViewAmounts)
            if (state.loaded && state.rows.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.ReceiptLong,
                    title = stringResource(R.string.expenses_ledger_empty_title),
                    message = stringResource(R.string.expenses_ledger_empty_message),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(state.rows, key = { it.expense.id }) { row ->
                        LedgerEntryRow(
                            row = row,
                            attachments = state.attachmentsByExpense[row.expense.id].orEmpty(),
                            googleUnlinked = state.googleUnlinked,
                            openingAttachmentId = openingAttachmentId,
                            onOpenAttachment = viewModel::openAttachment,
                            canEdit = state.canEditEntries,
                            canDelete = state.canDeleteEntries,
                            masked = !state.canViewAmounts,
                            onEdit = { onEditEntry(row.expense.direction, row.expense.id) },
                            onDelete = { confirmDeleteId = row.expense.id },
                            showEventTarget = state.showEventTargets[row.expense.id]?.takeIf { state.canOpenBookings },
                            onOpenBooking = viewModel::openBooking,
                            modifier = animatedListItem(),
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    confirmDeleteId?.let { pendingId ->
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            title = { Text(stringResource(R.string.expenses_ledger_delete_title)) },
            text = { Text(stringResource(R.string.expenses_ledger_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteEntry(pendingId)
                    confirmDeleteId = null
                }) { Text(stringResource(R.string.common_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteId = null }) { Text(stringResource(R.string.common_action_cancel)) }
            },
        )
    }

    if (showEditParty) {
        state.party?.let { party ->
            EditPartyDialog(
                initialName = party.name,
                initialPhone = party.phone.orEmpty(),
                initialBusinessRelated = party.businessRelated,
                businessName = state.businessName,
                error = editPartyError,
                onErrorConsumed = viewModel::clearEditPartyError,
                onDismiss = {
                    viewModel.clearEditPartyError()
                    showEditParty = false
                },
                onSave = { name, phone, businessRelated -> viewModel.saveParty(name, phone, businessRelated) },
            )
        }
    }

    if (confirmDeleteParty) {
        state.party?.let { party ->
            AlertDialog(
                onDismissRequest = { confirmDeleteParty = false },
                title = { Text(stringResource(R.string.expenses_party_delete_confirm_title, party.name)) },
                text = { Text(stringResource(R.string.expenses_party_delete_confirm_message)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDeleteParty = false
                        viewModel.deleteParty()
                    }) { Text(stringResource(R.string.common_action_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteParty = false }) { Text(stringResource(R.string.common_action_cancel)) }
                },
            )
        }
    }

    // Full-screen in-app viewer for IMAGE attachments (ADR-052/053): fullscreen toggle,
    // save-to-Downloads, and — gated by expenses.delete/edit, the entry-row convention —
    // delete-with-confirmation ("the bill will be removed").
    expandedImage?.let { expanded ->
        val deleteAction =
            if (state.canDeleteEntries || state.canEditEntries) {
                ImageViewerDeleteAction(
                    confirmTitle = stringResource(R.string.expenses_attachment_view_delete_title),
                    confirmMessage = stringResource(R.string.expenses_attachment_view_delete_message),
                    onConfirmed = { viewModel.deleteAttachment(expanded.attachment) },
                )
            } else {
                null
            }
        ImageViewerDialog(
            model = expanded.file,
            contentDescription = stringResource(R.string.expenses_ledger_attachment_expanded),
            onDismiss = { expandedImage = null },
            downloadSource = expanded.file,
            downloadFileName = expanded.attachment.attachment.fileName,
            downloadMimeType = expanded.attachment.attachment.mimeType,
            deleteAction = deleteAction,
        )
    }

    if (showAttachmentLinkPrompt) {
        // Link-Google-to-view dialog (ADR-052): the tapped file is only in Drive and no
        // account is linked. Connect runs the link flow in place (same plumbing as the
        // add-entry prompt) and then re-opens the attachment; Later just dismisses.
        AlertDialog(
            onDismissRequest = viewModel::dismissAttachmentLinkPrompt,
            title = { Text(stringResource(R.string.expenses_attachment_view_link_title)) },
            text = { Text(stringResource(R.string.expenses_attachment_view_link_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.linkGoogleToView(context) }, enabled = !attachmentLinking) {
                    Text(stringResource(R.string.expenses_google_prompt_connect))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissAttachmentLinkPrompt, enabled = !attachmentLinking) {
                    Text(stringResource(R.string.expenses_google_prompt_later))
                }
            },
        )
    }
}

/** The image the full-screen viewer is showing: the resolved local file + its row. */
private data class ExpandedAttachmentImage(
    val file: File,
    val attachment: AttachmentWithLocalState,
)

/**
 * Hands a non-image attachment (PDF) to an external viewer via the expenses
 * [androidx.core.content.FileProvider] + `ACTION_VIEW` chooser (ADR-052). Returns false
 * when no installed app can display the type — the caller shows the localized message.
 */
private fun openWithExternalApp(
    context: Context,
    file: File,
    mimeType: String,
): Boolean {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.expenses.fileprovider", file)
    val intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The manifest <queries> block makes this resolvable check honest on API 30+.
    if (intent.resolveActivity(context.packageManager) == null) return false
    return try {
        context.startActivity(Intent.createChooser(intent, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/**
 * Edit-party dialog (ADR-028): full parity with the add-person form — name (deduped
 * against the business's other parties), optional phone, business/personal pill.
 */
@Composable
private fun EditPartyDialog(
    initialName: String,
    initialPhone: String,
    initialBusinessRelated: Boolean,
    businessName: String,
    error: EditPartyError?,
    onErrorConsumed: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String, businessRelated: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var phone by remember { mutableStateOf(initialPhone) }
    var businessRelated by remember { mutableStateOf(initialBusinessRelated) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.expenses_party_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        onErrorConsumed()
                    },
                    label = { Text(stringResource(R.string.expenses_add_person_name_label)) },
                    isError = error != null,
                    supportingText = {
                        when (error) {
                            EditPartyError.EMPTY_NAME -> Text(stringResource(R.string.expenses_add_person_name_required))
                            EditPartyError.DUPLICATE_NAME -> Text(stringResource(R.string.expenses_person_duplicate_exists))
                            null -> Unit
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text(stringResource(R.string.expenses_add_person_phone_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                BusinessRelatedPill(
                    businessName = businessName,
                    businessRelated = businessRelated,
                    onBusinessRelatedChange = { businessRelated = it },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, phone, businessRelated) }) { Text(stringResource(R.string.common_action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_action_cancel)) }
        },
    )
}

@Composable
private fun NetBalanceHeader(
    netBalancePaise: Long,
    masked: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.expenses_ledger_net_balance_label), style = MaterialTheme.typography.bodyLarge)
        AmountText(
            amountPaise = if (netBalancePaise < 0) -netBalancePaise else netBalancePaise,
            tone = if (netBalancePaise >= 0) AmountTone.MONEY_OUT else AmountTone.MONEY_IN,
            style = MaterialTheme.typography.titleLarge,
            masked = masked,
        )
    }
}

@Composable
private fun LedgerEntryRow(
    row: LedgerRow,
    attachments: List<AttachmentWithLocalState>,
    googleUnlinked: Boolean,
    openingAttachmentId: String?,
    onOpenAttachment: (AttachmentWithLocalState) -> Unit,
    canEdit: Boolean,
    canDelete: Boolean,
    masked: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    /** Non-null only when the row's booking resolved AND the member holds booking.view (ADR-106 §3). */
    showEventTarget: ShowEventTarget? = null,
    onOpenBooking: (ShowEventTarget) -> Unit = {},
) {
    val expense = row.expense
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            // Entry date stamp above the notes = metadata (ADR-093 reconciliation, web
            // PartyLedger parity) so the stamp and the free-text notes never read as one block.
            MetadataText(
                text = expense.expenseDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(FormatLocale.default())),
            )
            expense.notes?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 2.dp))
            }
            // "Show event" (ADR-106 §3): an ACTION (small outlined chip), not MetadataText.
            // Absent without booking.view or when the booking is not resolvable locally.
            showEventTarget?.let { target ->
                ShowEventChip(
                    onClick = { onOpenBooking(target) },
                    modifier = Modifier.padding(top = 4.dp).testTag("ledger_show_event"),
                )
            }
            if (attachments.isNotEmpty()) {
                // Scrollable single line: several 56dp thumbs overflow the entry column
                // on narrow screens (the trailing amount column shrinks the space further).
                ChipRow(modifier = Modifier.padding(top = 8.dp)) {
                    attachments.forEach { attachment ->
                        AttachmentThumbnail(
                            attachment = attachment,
                            googleUnlinked = googleUnlinked,
                            opening = openingAttachmentId == attachment.attachment.id,
                            onClick = { onOpenAttachment(attachment) },
                        )
                    }
                }
            }
            AssistChip(
                onClick = {},
                enabled = false,
                label = {
                    Text(
                        stringResource(
                            R.string.expenses_ledger_balance_after,
                            if (masked) {
                                AmountFormatter.MASKED
                            } else {
                                AmountFormatter.format(if (row.balanceAfterPaise < 0) -row.balanceAfterPaise else row.balanceAfterPaise)
                            },
                        ),
                    )
                },
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            AmountText(
                amountPaise = expense.amountPaise,
                tone = if (expense.direction == ExpenseDirection.PAID) AmountTone.MONEY_OUT else AmountTone.MONEY_IN,
                style = MaterialTheme.typography.titleMedium,
                masked = masked,
            )
            PermissionGate(allowed = canEdit || canDelete) {
                EntryMenu(showEdit = canEdit, showDelete = canDelete, onEdit = onEdit, onDelete = onDelete)
            }
        }
    }
}

/** "Show event" (ADR-106 §3): opens the linked booking's card — `labelSmall` outlined assist chip. */
@Composable
private fun ShowEventChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(R.string.expenses_ledger_show_event), style = MaterialTheme.typography.labelSmall) },
        leadingIcon = { Icon(Icons.Filled.Event, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
        modifier = modifier,
    )
}

@Composable
private fun EntryMenu(
    showEdit: Boolean,
    showDelete: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        ExplainableIcon(
            icon = Icons.Filled.MoreVert,
            explanationRes = R.string.expenses_ledger_entry_menu,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (showEdit) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_action_edit)) },
                    onClick = {
                        expanded = false
                        onEdit()
                    },
                )
            }
            if (showDelete) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_action_delete)) },
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun AttachmentThumbnail(
    attachment: AttachmentWithLocalState,
    googleUnlinked: Boolean,
    opening: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)) {
        val localFile = attachment.localCachePath?.let(::File)?.takeIf { it.exists() }
        if (attachment.attachment.mimeType.startsWith("image/") && localFile != null) {
            AsyncImage(
                model = localFile,
                contentDescription = stringResource(R.string.expenses_ledger_attachment_thumbnail),
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
            )
        } else {
            Surface(
                modifier = Modifier.size(56.dp),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Description,
                        contentDescription = stringResource(R.string.expenses_ledger_attachment_thumbnail),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
        if (attachment.isPendingUpload) {
            // Visible pending badge (§4.2): the file has not reached Google Drive yet.
            // Unlinked users get a distinct icon + hint pointing at the Settings link flow —
            // without a linked account "waiting to upload" would wait forever.
            ExplainableIcon(
                icon = if (googleUnlinked) Icons.Filled.CloudOff else Icons.Filled.CloudUpload,
                explanationRes =
                    if (googleUnlinked) {
                        R.string.expenses_ledger_pending_upload_unlinked
                    } else {
                        R.string.expenses_ledger_pending_upload
                    },
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.align(Alignment.TopEnd).size(24.dp),
            )
        }
        if (opening) {
            // Loading indicator while the file is fetched (Drive download, ADR-052).
            val openingDescription = stringResource(R.string.expenses_ledger_attachment_opening)
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f))
                        .semantics { contentDescription = openingDescription },
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            }
        }
    }
}
