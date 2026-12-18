// SPDX-FileCopyrightText: 2026 Benjamin Aicheler
// SPDX-License-Identifier: AGPL-3.0-or-later

package io.github.benjamin_aicheler.lastmeeting.ui.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.benjamin_aicheler.lastmeeting.R
import io.github.benjamin_aicheler.lastmeeting.ui.theme.AppIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onNavigateBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.title_licenses)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = AppIcons.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.licenses_intro),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            items(OPEN_SOURCE_NOTICES, key = { it.nameRes }) { notice ->
                OpenSourceNoticeCard(notice)
            }
        }
    }
}

@Composable
private fun OpenSourceNoticeCard(notice: OpenSourceNotice) {
    val context = LocalContext.current
    var expanded by rememberSaveable(notice.nameRes) { mutableStateOf(false) }

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = stringResource(notice.nameRes), style = MaterialTheme.typography.titleMedium)
            Text(text = stringResource(notice.copyrightRes), style = MaterialTheme.typography.bodySmall)
            Text(
                text = stringResource(R.string.label_license, stringResource(notice.license.nameRes)),
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = { expanded = !expanded }) {
                Text(
                    text = stringResource(
                        if (expanded) R.string.action_hide_license_text else R.string.action_show_license_text
                    )
                )
            }
            if (expanded) {
                // Raw texts are small (< 40 KB) local resources; reading them on demand avoids
                // holding every license in memory while the list is collapsed.
                val licenseText = remember(notice.license) { context.readLicenseText(notice.license) }
                SelectionContainer {
                    Text(
                        text = licenseText,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
