package com.itsluminous.samaroh.feature.inventory.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import com.itsluminous.samaroh.core.designsystem.component.AmountText
import com.itsluminous.samaroh.core.designsystem.component.EmptyState
import com.itsluminous.samaroh.core.designsystem.component.ExplainableIcon
import com.itsluminous.samaroh.core.designsystem.component.FitButton
import com.itsluminous.samaroh.core.designsystem.component.FitButtonRow
import com.itsluminous.samaroh.core.designsystem.component.ImageViewerDialog
import com.itsluminous.samaroh.core.designsystem.component.MetadataText
import com.itsluminous.samaroh.core.designsystem.component.PermissionGate
import com.itsluminous.samaroh.core.designsystem.theme.animatedListItem
import com.itsluminous.samaroh.core.i18n.AmountFormatter
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.InventoryTransaction
import com.itsluminous.samaroh.core.model.TxnType
import com.itsluminous.samaroh.feature.inventory.ItemDetailViewModel
import com.itsluminous.samaroh.feature.inventory.MasterlistViewModel
import com.itsluminous.samaroh.feature.inventory.SavedTransaction
import com.itsluminous.samaroh.feature.inventory.TransactionMutationEvent
import com.itsluminous.samaroh.feature.inventory.domain.formatQuantity
import com.itsluminous.samaroh.feature.inventory.image.ItemPhoto
import com.itsluminous.samaroh.feature.inventory.image.rememberItemImageModel
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

/**
 * Per-item detail screen (§4.3 parity): header with photo, name, stock and FIFO total
 * value; a bottom bar with two big Add/Remove buttons (party-ledger geometry, inventory
 * colors) opening the transaction dialog pre-selected to this item; and the
 * newest-first transaction history, windowed 20 at a time with Load more. Each history
 * row carries an Edit/Delete overflow menu gated by inventory.edit/delete (ADR-070).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemDetailScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ItemDetailViewModel = hiltViewModel(),
    masterlistViewModel: MasterlistViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val editor by masterlistViewModel.editor.collectAsState()
    val deleteRequest by masterlistViewModel.deleteRequest.collectAsState()
    val canManage by masterlistViewModel.canManageMasterItems.collectAsState()
    // ADR-039: inventory.view_amounts off masks values/prices as ₹••• (quantities stay).
    val canViewAmounts by viewModel.canViewAmounts.collectAsState()
    // ADR-070 gates: per-row Edit/Delete in the transaction history's overflow menu.
    val canEditTxns by viewModel.canEditTransactions.collectAsState()
    val canDeleteTxns by viewModel.canDeleteTransactions.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var dialogType by remember { mutableStateOf<TxnType?>(null) }
    var expandedPhoto by remember { mutableStateOf<ItemPhoto?>(null) }
    var overflowMenu by remember { mutableStateOf(false) }
    var editingTransaction by remember { mutableStateOf<InventoryTransaction?>(null) }
    var editRejected by remember { mutableStateOf(false) }
    var confirmDeleteTransactionId by remember { mutableStateOf<String?>(null) }

    val updatedText = stringResource(R.string.inventory_txn_updated)
    val deletedText = stringResource(R.string.inventory_txn_deleted)
    val rejectedText = stringResource(R.string.inventory_txn_error_history_negative)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                TransactionMutationEvent.UPDATED -> {
                    editingTransaction = null
                    editRejected = false
                    snackbarHostState.showSnackbar(updatedText)
                }
                TransactionMutationEvent.DELETED -> snackbarHostState.showSnackbar(deletedText)
                TransactionMutationEvent.REJECTED_NEGATIVE_STOCK ->
                    if (editingTransaction != null) {
                        // Keep the edit dialog open with the inline localized error.
                        editRejected = true
                    } else {
                        snackbarHostState.showSnackbar(rejectedText)
                    }
            }
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = uiState.item?.name.orEmpty(),
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    ExplainableIcon(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        explanationRes = R.string.inventory_detail_back,
                        onClick = onBack,
                    )
                },
                actions = {
                    // Edit/delete affordance (party-ledger parity): overflow menu opening
                    // the SAME editor dialog + delete flow as the Masterlist screen.
                    val item = uiState.item
                    if (item != null && canManage) {
                        Box {
                            ExplainableIcon(
                                icon = Icons.Filled.MoreVert,
                                explanationRes = R.string.inventory_detail_more_options,
                                onClick = { overflowMenu = true },
                            )
                            DropdownMenu(expanded = overflowMenu, onDismissRequest = { overflowMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.inventory_detail_edit_item)) },
                                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    onClick = {
                                        overflowMenu = false
                                        masterlistViewModel.openEditor(item)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.inventory_detail_delete_item)) },
                                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                                    onClick = {
                                        overflowMenu = false
                                        masterlistViewModel.requestDelete(item)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            // Add/Remove moved to a bottom bar (party-ledger parity: same two big
            // 56dp weighted buttons, titleMedium labels) while KEEPING inventory's own
            // button treatment — filled-primary Add, outlined Remove — instead of the
            // ledger's red/green money semantics. §3 gate: hidden without inventory.create.
            val canRecord by viewModel.canRecordTransactions.collectAsState()
            // FitButtonRow: labels (beside their 24dp icons) shrink together to one line at
            // large font sizes instead of wrapping into the fixed 56dp height.
            if (canRecord && uiState.item != null) {
                FitButtonRow(
                    modifier = Modifier.padding(16.dp),
                    textStyle = MaterialTheme.typography.titleMedium,
                    spacing = 12.dp,
                    buttonModifier = Modifier.heightIn(min = 56.dp),
                    buttons =
                        listOf(
                            FitButton(stringResource(R.string.inventory_txn_type_add), extraWidth = 24.dp) { m, padding, label ->
                                Button(onClick = { dialogType = TxnType.ADD }, contentPadding = padding, modifier = m) {
                                    Icon(imageVector = Icons.Filled.Add, contentDescription = null)
                                    label()
                                }
                            },
                            FitButton(stringResource(R.string.inventory_txn_type_remove), extraWidth = 24.dp) { m, padding, label ->
                                OutlinedButton(onClick = { dialogType = TxnType.REMOVE }, contentPadding = padding, modifier = m) {
                                    Icon(imageVector = Icons.Filled.Remove, contentDescription = null)
                                    label()
                                }
                            },
                        ),
                )
            }
        },
    ) { padding ->
        val item = uiState.item
        if (!uiState.loading && item == null) {
            // Item deleted (or never existed): nothing to show here.
            EmptyState(
                icon = Icons.AutoMirrored.Filled.ReceiptLong,
                title = stringResource(R.string.inventory_detail_empty),
                message = "",
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                if (item != null) {
                    ItemDetailHeader(
                        name = item.name,
                        unit = item.unit,
                        photo = ItemPhoto(itemId = item.id, imagePath = item.imagePath, driveImageId = item.driveImageId),
                        currentQuantity = uiState.currentQuantity,
                        totalValuePaise = uiState.totalValuePaise,
                        masked = !canViewAmounts,
                        onImageTap = { photo -> expandedPhoto = photo },
                    )
                }
            }
            item(key = "history-title") {
                Text(
                    text = stringResource(R.string.inventory_detail_transactions_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                )
            }
            if (!uiState.loading && uiState.totalTransactionCount == 0) {
                item(key = "history-empty") {
                    Text(
                        text = stringResource(R.string.inventory_detail_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(uiState.transactions, key = { it.id }) { txn ->
                TransactionRowCard(
                    txn = txn,
                    unit = item?.unit.orEmpty(),
                    masked = !canViewAmounts,
                    canEdit = canEditTxns,
                    canDelete = canDeleteTxns,
                    onEdit = {
                        editRejected = false
                        editingTransaction = txn
                    },
                    onDelete = { confirmDeleteTransactionId = txn.id },
                    modifier = animatedListItem(),
                )
            }
            item(key = "footer") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                ) {
                    if (uiState.totalTransactionCount > 0) {
                        Text(
                            text =
                                stringResource(
                                    R.string.inventory_detail_showing_count,
                                    uiState.transactions.size.toString(),
                                    uiState.totalTransactionCount.toString(),
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (uiState.hasMore) {
                        TextButton(onClick = viewModel::loadMore) {
                            Text(stringResource(R.string.inventory_detail_load_more))
                        }
                    }
                }
            }
        }
    }

    dialogType?.let { type ->
        RecordTransactionDialog(
            onDismiss = { dialogType = null },
            preselectedItemId = viewModel.itemId,
            initialType = type,
            onSaved = { saved ->
                scope.launch { snackbarHostState.showSnackbar(savedTransactionMessage(context, saved, masked = !canViewAmounts)) }
            },
        )
    }

    // ADR-070: per-row edit — saving runs the FIFO replay; a rejected save keeps the
    // dialog open with the inline negative-stock error.
    editingTransaction?.let { txn ->
        EditTransactionDialog(
            transaction = txn,
            showRejectedError = editRejected,
            onDismiss = {
                editingTransaction = null
                editRejected = false
            },
            onSave = viewModel::updateTransaction,
        )
    }

    // ADR-070: per-row delete confirmation (entry-row convention) — a confirmed delete
    // tombstones the row and replays the item's FIFO history.
    confirmDeleteTransactionId?.let { pendingId ->
        AlertDialog(
            onDismissRequest = { confirmDeleteTransactionId = null },
            title = { Text(stringResource(R.string.inventory_txn_delete_confirm_title)) },
            text = { Text(stringResource(R.string.inventory_txn_delete_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteTransaction(pendingId)
                    confirmDeleteTransactionId = null
                }) { Text(stringResource(R.string.common_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTransactionId = null }) { Text(stringResource(R.string.common_action_cancel)) }
            },
        )
    }

    editor?.let { state ->
        MasterItemEditorDialog(state = state, viewModel = masterlistViewModel)
    }

    deleteRequest?.let { request ->
        // Same delete flow as the Masterlist (delete-blocked-if-transactions rule);
        // a confirmed delete leaves the now-gone item's screen.
        MasterItemDeleteDialogs(request = request, viewModel = masterlistViewModel, onDeleted = onBack)
    }

    // ADR-053 viewer: fullscreen + save-to-Downloads (local-file photos only); photo
    // removal lives in the masterlist editor, not here.
    expandedPhoto?.let { photo ->
        val resolved = rememberItemImageModel(photo)
        ImageViewerDialog(
            model = resolved,
            contentDescription = stringResource(R.string.inventory_image_expanded),
            onDismiss = { expandedPhoto = null },
            downloadSource = resolved?.takeIf { it.exists() },
            downloadMimeType = "image/webp",
        )
    }
}

/** Localized snackbar text for a recorded transaction (remove includes the FIFO cost). */
fun savedTransactionMessage(
    context: android.content.Context,
    saved: SavedTransaction,
    masked: Boolean = false,
): String =
    when (saved.type) {
        TxnType.ADD -> context.getString(R.string.inventory_txn_saved_add)
        TxnType.REMOVE ->
            context.getString(
                R.string.inventory_txn_saved_remove,
                if (masked) AmountFormatter.MASKED else AmountFormatter.format(saved.totalValuePaise),
            )
    }

@Composable
private fun ItemDetailHeader(
    name: String,
    unit: String,
    photo: ItemPhoto,
    currentQuantity: Double,
    totalValuePaise: Long,
    masked: Boolean,
    onImageTap: (ItemPhoto) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val imageModel = rememberItemImageModel(photo)
                if (imageModel != null) {
                    AsyncImage(
                        model = imageModel,
                        contentDescription = name,
                        modifier =
                            Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onImageTap(photo) },
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        modifier = Modifier.size(72.dp),
                        tint = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text =
                            stringResource(
                                R.string.inventory_list_quantity_with_unit,
                                formatQuantity(currentQuantity),
                                unitDisplayLabel(unit),
                            ),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.inventory_detail_total_value),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AmountText(amountPaise = totalValuePaise, style = MaterialTheme.typography.titleMedium, masked = masked)
                    }
                }
            }
        }
    }
}

@Composable
private fun TransactionRowCard(
    txn: InventoryTransaction,
    unit: String,
    masked: Boolean,
    canEdit: Boolean,
    canDelete: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TxnTypeChip(type = txn.transactionType)
                // Transaction timestamp = metadata (ADR-093 reconciliation, web ItemDetail parity).
                MetadataText(text = formatDateTime(txn.transactionDate), modifier = Modifier.weight(1f))
                AmountText(
                    amountPaise = (txn.quantity * txn.unitPricePaise).roundToLong(),
                    style = MaterialTheme.typography.titleSmall,
                    masked = masked,
                )
                // ADR-070: per-row overflow menu (ledger entry-row parity), gated by
                // inventory.edit / inventory.delete — hidden entirely without either.
                PermissionGate(allowed = canEdit || canDelete) {
                    TransactionRowMenu(showEdit = canEdit, showDelete = canDelete, onEdit = onEdit, onDelete = onDelete)
                }
            }
            Text(
                text =
                    stringResource(
                        R.string.inventory_detail_qty_at_price,
                        formatQuantity(txn.quantity),
                        unitDisplayLabel(unit),
                        if (masked) AmountFormatter.MASKED else AmountFormatter.format(txn.unitPricePaise),
                    ),
                style = MaterialTheme.typography.bodyLarge,
            )
            txn.notes?.let { notes ->
                // Content next to a metadata line stays onSurface (ADR-093 §3).
                Text(text = notes, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Three-dots Edit/Delete menu of one history row (expenses entry-menu parity, ADR-070). */
@Composable
private fun TransactionRowMenu(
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
            explanationRes = R.string.inventory_txn_menu,
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (showEdit) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_action_edit)) },
                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onEdit()
                    },
                )
            }
            if (showDelete) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_action_delete)) },
                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/** Colored ADD/REMOVE marker on a history row. */
@Composable
private fun TxnTypeChip(type: TxnType) {
    val (container, content, labelRes) =
        when (type) {
            TxnType.ADD ->
                Triple(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer,
                    R.string.inventory_txn_type_add,
                )
            TxnType.REMOVE ->
                Triple(
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                    R.string.inventory_txn_type_remove,
                )
        }
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.small) {
        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
            Text(text = stringResource(labelRes), style = MaterialTheme.typography.labelMedium)
        }
    }
}
