package com.itsluminous.samaroh.feature.menu.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.itsluminous.samaroh.core.data.navigation.NavModuleIds
import com.itsluminous.samaroh.core.designsystem.theme.SamarohTheme
import com.itsluminous.samaroh.core.i18n.R
import com.itsluminous.samaroh.feature.menu.ui.MenuScreenScaffold

/** Test tags of the Tabs page. */
object TabsScreenTags {
    fun show(module: String) = "tabs_show_$module"

    fun landing(module: String) = "tabs_landing_$module"
}

/**
 * Settings → Tabs (ADR-119; kupraki's pick, "Option B without the preview"): which tabs show
 * in the bar and which one the app opens on, for the open business on this device. With
 * fewer than two modules to choose from the page closes itself (back to Settings), as the
 * shared contract asks of its route.
 */
@Composable
fun TabsScreen(
    onBack: () -> Unit,
    viewModel: TabsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val currentOnBack by rememberUpdatedState(onBack)
    LaunchedEffect(state.loaded, state.available) {
        if (state.loaded && !state.available) currentOnBack()
    }
    MenuScreenScaffold(titleRes = R.string.settings_tabs_title, onBack = onBack) {
        if (state.available) {
            TabsContent(state = state, onShow = viewModel::setShown, onLanding = viewModel::setLanding)
        }
    }
}

@Composable
fun TabsContent(
    state: TabsUiState,
    onShow: (String, Boolean) -> Unit,
    onLanding: (String) -> Unit,
) {
    Column {
        Text(
            text = stringResource(R.string.settings_tabs_scope_device, state.businessName),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        TabsSectionHeader(R.string.settings_tabs_show_title)
        val single = state.shown.size == 1
        state.permitted.forEach { module ->
            val on = module in state.shown
            // The last ticked tab cannot be turned off (shared §6 rule 3).
            val locked = on && single
            val label = stringResource(moduleLabelRes(module))
            val a11y = stringResource(R.string.settings_tabs_show_a11y, label)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(value = on, enabled = !locked, role = Role.Checkbox) { onShow(module, it) }
                        .semantics(mergeDescendants = true) { contentDescription = a11y }
                        .padding(horizontal = 16.dp)
                        .testTag(TabsScreenTags.show(module)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = on, onCheckedChange = null, enabled = !locked)
                Icon(
                    imageVector = moduleIcon(module),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp).size(24.dp),
                )
                Text(text = label, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (single) TabsHint(R.string.settings_tabs_min_one, warn = true)
        if (state.someLocked) TabsHint(R.string.settings_tabs_locked_hint)
        if (single) {
            // One tab on: no bar and no landing to choose (rule 8).
            TabsHint(R.string.settings_tabs_single_note)
        } else {
            TabsSectionHeader(R.string.settings_tabs_landing_title)
            Column(modifier = Modifier.selectableGroup()) {
                state.shown.forEach { module ->
                    val label = stringResource(moduleLabelRes(module))
                    val a11y = stringResource(R.string.settings_tabs_landing_a11y, label)
                    val selected = module == state.landing
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .selectable(selected = selected, role = Role.RadioButton) { onLanding(module) }
                                .semantics(mergeDescendants = true) { contentDescription = a11y }
                                .padding(horizontal = 16.dp)
                                .testTag(TabsScreenTags.landing(module)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabsSectionHeader(
    @StringRes titleRes: Int,
) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun TabsHint(
    @StringRes textRes: Int,
    warn: Boolean = false,
) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = if (warn) SamarohTheme.semanticColors.tentative else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
    )
}

/** Decorative module icon, the same as the bottom bar's. */
private fun moduleIcon(module: String): ImageVector =
    when (module) {
        NavModuleIds.BOOKING -> Icons.Filled.CalendarMonth
        NavModuleIds.EXPENSES -> Icons.Filled.AccountBalanceWallet
        NavModuleIds.INVENTORY -> Icons.Filled.Inventory2
        NavModuleIds.NOTES -> Icons.AutoMirrored.Filled.StickyNote2
        else -> Icons.Filled.Folder
    }
