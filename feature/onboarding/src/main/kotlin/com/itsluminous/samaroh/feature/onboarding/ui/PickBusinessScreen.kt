package com.itsluminous.samaroh.feature.onboarding.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.itsluminous.samaroh.core.data.session.BusinessChoice
import com.itsluminous.samaroh.core.i18n.R

/**
 * First-sign-in business picker (ADR-116, design Option B): shown once after a fresh
 * sign-in when the account can use two or more businesses and nothing usable is
 * remembered on this device. Same rows as the switcher sheet, full screen, no current
 * marker (nothing is open yet), and Create new business LAST. [enabled] is false while a
 * pick is being applied, so a double tap cannot select twice.
 */
@Composable
fun PickBusinessScreen(
    businesses: List<BusinessChoice>,
    onPick: (String) -> Unit,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.business_picker_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
        )
        Text(
            text = stringResource(R.string.business_picker_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
        )
        // Until the usable set has loaded there is nothing to pick (and no stray Create tap).
        if (businesses.isEmpty()) return@Column
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(businesses, key = { it.business.id }) { choice ->
                BusinessChoiceRow(
                    choice = choice,
                    current = false,
                    onClick = { if (enabled) onPick(choice.business.id) },
                )
            }
            item(key = "create") {
                HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
                CreateBusinessRow(onClick = { if (enabled) onCreate() })
            }
        }
    }
}
