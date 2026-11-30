package com.itsluminous.samaroh.feature.notes.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.itsluminous.samaroh.core.data.color.BookingColorCatalog
import com.itsluminous.samaroh.core.designsystem.component.EmptyState
import com.itsluminous.samaroh.core.designsystem.component.ExplainableIcon
import com.itsluminous.samaroh.core.designsystem.component.FitButton
import com.itsluminous.samaroh.core.designsystem.component.FitButtonRow
import com.itsluminous.samaroh.core.designsystem.component.parseHexColor
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.core.model.NoteKind
import com.itsluminous.samaroh.feature.notes.domain.NoteCardData
import com.itsluminous.samaroh.feature.notes.domain.NotesFilter
import com.itsluminous.samaroh.feature.notes.domain.NotesSection
import com.itsluminous.samaroh.feature.notes.share.NotesShare
import kotlinx.coroutines.launch

/**
 * Keep-style notes home (ADR-077): hamburger drawer (Notes / Completed / Trash /
 * tag filters), live search bar, pinned-first row-major card grid, two bottom create
 * buttons (the expenses gave/got bar shape) and the note popup dialog.
 */
@Composable
fun NotesHomeScreen(
    modifier: Modifier = Modifier,
    viewModel: NotesHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.eventFlow.collect { event ->
            when (event) {
                is NotesEvent.ShareText -> NotesShare.shareText(context, event.text)
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier,
        drawerContent = {
            NotesDrawer(
                state = state,
                onSection = { section ->
                    viewModel.selectSection(section)
                    scope.launch { drawerState.close() }
                },
                onTag = { tagId ->
                    viewModel.selectTag(tagId)
                    scope.launch { drawerState.close() }
                },
                onManageTags = viewModel::openManageTags,
            )
        },
    ) {
        Scaffold(
            bottomBar = {
                // §3 gate: members without notes.create never see the create buttons.
                // Same bar shape as the expenses ledger's You gave / You got (ADR-077).
                // FitButtonRow: labels shrink together to one line at large font sizes instead
                // of wrapping (and being clipped by a fixed 56dp height).
                if (state.canCreate && state.section == NotesSection.NOTES) {
                    val tertiary = MaterialTheme.colorScheme.tertiary
                    FitButtonRow(
                        modifier = Modifier.padding(16.dp),
                        textStyle = MaterialTheme.typography.titleMedium,
                        spacing = 12.dp,
                        buttonModifier = Modifier.heightIn(min = 56.dp),
                        buttons =
                            listOfNotNull(
                                FitButton(stringResource(R.string.notes_home_create_note)) { m, padding, label ->
                                    Button(
                                        onClick = { viewModel.startCreate(NoteKind.NOTE) },
                                        contentPadding = padding,
                                        modifier = m,
                                    ) { label() }
                                },
                                // Create checklist additionally needs the normalized
                                // view_checklists grant (ADR-082): a member who can't SEE
                                // checklists would create one they can never find again.
                                if (state.canViewChecklists) {
                                    FitButton(stringResource(R.string.notes_home_create_checklist)) { m, padding, label ->
                                        Button(
                                            onClick = { viewModel.startCreate(NoteKind.CHECKLIST) },
                                            colors = ButtonDefaults.buttonColors(containerColor = tertiary),
                                            contentPadding = padding,
                                            modifier = m,
                                        ) { label() }
                                    }
                                } else {
                                    null
                                },
                            ),
                    )
                }
            },
        ) { padding ->
            Column(modifier = Modifier.padding(padding).fillMaxSize()) {
                // Top bar: hamburger + live search field (title/content/tag, ADR-077).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    ExplainableIcon(
                        icon = Icons.Filled.Menu,
                        explanationRes = R.string.notes_drawer_open,
                        onClick = { scope.launch { drawerState.open() } },
                    )
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::setSearchQuery,
                        label = { Text(stringResource(R.string.notes_home_search_placeholder)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp),
                    )
                }
                if (state.section == NotesSection.TRASH) {
                    // "Items in trash are removed after 30 days" (ADR-077 purge sweep).
                    Text(
                        text = stringResource(R.string.notes_trash_notice),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                NotesGridOrEmpty(state = state, viewModel = viewModel)
            }
        }
    }

    state.editor?.let { editor ->
        NoteEditorDialog(
            editor = editor,
            state = state,
            viewModel = viewModel,
        )
    }
    state.confirmPurgeId?.let { PurgeConfirmDialog(viewModel) }
    state.manageTags?.let { manage ->
        ManageTagsDialog(manage = manage, state = state, viewModel = viewModel)
    }
}

/** Cap for the notes drawer width — 70% of the screen (owner feedback: full-width drawer). */
private const val DRAWER_WIDTH_FRACTION = 0.7f

@Composable
private fun NotesDrawer(
    state: NotesHomeState,
    onSection: (NotesSection) -> Unit,
    onTag: (String) -> Unit,
    onManageTags: () -> Unit,
) {
    // Owner feedback: the drawer used to span nearly the full screen; cap it at 70%
    // of the screen width (M3 look kept, content scrolls when it overflows).
    ModalDrawerSheet(modifier = Modifier.fillMaxWidth(DRAWER_WIDTH_FRACTION)) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            Spacer(modifier = Modifier.height(12.dp))
            NavigationDrawerItem(
                label = { Text(stringResource(R.string.notes_drawer_notes)) },
                icon = { Icon(Icons.AutoMirrored.Filled.StickyNote2, contentDescription = null) },
                selected = state.section == NotesSection.NOTES && state.selectedTagId == null,
                onClick = { onSection(NotesSection.NOTES) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text(stringResource(R.string.notes_drawer_completed)) },
                icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) },
                selected = state.section == NotesSection.COMPLETED,
                onClick = { onSection(NotesSection.COMPLETED) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text(stringResource(R.string.notes_drawer_trash)) },
                icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                selected = state.section == NotesSection.TRASH,
                onClick = { onSection(NotesSection.TRASH) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            if (state.tags.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.notes_drawer_tags_header),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                    )
                    // Manage tags (feedback batch): rename/delete surface, notes.edit-gated.
                    if (state.canEdit) {
                        ExplainableIcon(
                            icon = Icons.Filled.Edit,
                            explanationRes = R.string.notes_tags_manage_open,
                            onClick = onManageTags,
                        )
                    }
                }
                state.tags.forEach { tag ->
                    NavigationDrawerItem(
                        label = { Text(tag.name) },
                        icon = { Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null) },
                        selected = state.selectedTagId == tag.id,
                        onClick = { onTag(tag.id) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun NotesGridOrEmpty(
    state: NotesHomeState,
    viewModel: NotesHomeViewModel,
) {
    val cards = state.pinned + state.others
    if (state.loaded && cards.isEmpty()) {
        when {
            state.sectionHasNotes || state.searchQuery.isNotBlank() || state.selectedTagId != null ->
                EmptyState(
                    icon = Icons.Filled.Search,
                    title = stringResource(R.string.notes_search_empty),
                    message = "",
                )
            state.section == NotesSection.COMPLETED ->
                EmptyState(
                    icon = Icons.Filled.CheckCircle,
                    title = stringResource(R.string.notes_completed_empty),
                    message = "",
                )
            state.section == NotesSection.TRASH ->
                EmptyState(
                    icon = Icons.Filled.Delete,
                    title = stringResource(R.string.notes_trash_empty),
                    message = "",
                )
            else ->
                EmptyState(
                    icon = Icons.AutoMirrored.Filled.StickyNote2,
                    title = stringResource(R.string.notes_home_empty_title),
                    message = stringResource(R.string.notes_home_empty_message),
                )
        }
        return
    }
    NotesGrid(
        pinned = state.pinned,
        others = state.others,
        noteCard = { card -> NoteCard(card, viewModel) },
    )
}

/**
 * Row-major two-column notes grid: cards flow strictly in item order — newest
 * top-left, 2nd top-right, 3rd on the next row's left, and so on. A
 * [LazyVerticalGrid] guarantees that zig-zag; the previous staggered grid placed
 * each card in the SHORTEST column, so uneven card heights visually stacked the
 * newest notes into one column (column-major look — owner bug report).
 * Pinned section stays above the others (ADR-077); headers span the full width.
 */
@Composable
internal fun NotesGrid(
    pinned: List<NoteCardData>,
    others: List<NoteCardData>,
    noteCard: @Composable (NoteCardData) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
    ) {
        // Pinned section above the others (ADR-077); headers only when both exist.
        val showHeaders = pinned.isNotEmpty() && others.isNotEmpty()
        if (showHeaders) {
            item(key = "header-pinned", span = { GridItemSpan(maxLineSpan) }) {
                GridHeader(stringResource(R.string.notes_home_pinned_header))
            }
        }
        items(pinned, key = { "pinned-${it.note.id}" }) { card ->
            noteCard(card)
        }
        if (showHeaders) {
            item(key = "header-others", span = { GridItemSpan(maxLineSpan) }) {
                GridHeader(stringResource(R.string.notes_home_others_header))
            }
        }
        items(others, key = { "other-${it.note.id}" }) { card ->
            noteCard(card)
        }
    }
}

@Composable
private fun GridHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

/** Max checklist rows previewed on a card before the "+N" overflow line. */
private const val CARD_CHECKLIST_PREVIEW = 4

@Composable
private fun NoteCard(
    card: NoteCardData,
    viewModel: NotesHomeViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette: BookingColorCatalog = viewModel.bookingColorsProvider
    val color = palette.byKey(card.note.color)
    val container = color?.let { parseHexColor(it.hex) } ?: MaterialTheme.colorScheme.surfaceVariant
    val onContainer = color?.let { parseHexColor(it.onHex) } ?: MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        onClick = { viewModel.openNote(card.note.id) },
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                card.note.title?.takeIf { it.isNotBlank() }?.let { title ->
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } ?: Spacer(modifier = Modifier.weight(1f))
                if (card.note.pinned) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = stringResource(R.string.notes_action_pin),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (card.note.kind == NoteKind.CHECKLIST) {
                // Blank-text items NEVER render (phantom empty rows — feedback batch).
                val preview = NotesFilter.checklistPreview(card.note)
                preview.take(CARD_CHECKLIST_PREVIEW).forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Inline toggle — gated on the normalized toggle_checklist
                        // grant (ADR-082); a no-op checkbox renders without it.
                        Checkbox(
                            checked = item.done,
                            onCheckedChange =
                                if (state.canToggleChecklist) {
                                    { viewModel.toggleChecklistItemInline(card.note.id, item.id) }
                                } else {
                                    null
                                },
                        )
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodyMedium,
                            // Done items strike through (ADR-082) — consistent with
                            // the popup's view and edit bodies.
                            textDecoration = if (item.done) TextDecoration.LineThrough else null,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val overflow = preview.size - CARD_CHECKLIST_PREVIEW
                if (overflow > 0) {
                    Text(
                        text = "+$overflow",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 12.dp, top = 2.dp),
                    )
                }
            } else {
                card.note.content?.takeIf { it.isNotBlank() }?.let { content ->
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (card.tags.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    card.tags.take(3).forEach { tag ->
                        Box(
                            modifier =
                                Modifier
                                    .background(
                                        color = onContainer.copy(alpha = 0.12f),
                                        shape = MaterialTheme.shapes.small,
                                    ).padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(text = tag.name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PurgeConfirmDialog(viewModel: NotesHomeViewModel) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = viewModel::dismissPurge,
        title = { Text(stringResource(R.string.notes_trash_delete_forever_title)) },
        text = { Text(stringResource(R.string.notes_trash_delete_forever_message)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = viewModel::confirmPurge) {
                Text(stringResource(R.string.common_action_delete))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = viewModel::dismissPurge) {
                Text(stringResource(R.string.common_action_cancel))
            }
        },
    )
}
