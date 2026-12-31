package com.simplesound.app.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simplesound.app.ui.AppViewModel
import com.simplesound.app.ui.RescanState
import com.simplesound.app.ui.theme.color
import com.simplesound.app.ui.theme.label
import com.simplesound.core.theme.AccentColor

/**
 * The Settings surface. v0.1 keeps it intentionally small: a single accent-color
 * picker and the entry point to "Manage tabs". Everything else is dark, roomy and
 * one tap deep, matching the reference app's unhurried feel.
 */
@Composable
fun SettingsScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    onManageTabs: () -> Unit,
    onAccentColor: () -> Unit = {},
    onSleepTimer: () -> Unit = {},
    onCrossfade: () -> Unit = {},
    onEdgeControlBar: () -> Unit = {},
    onAbout: () -> Unit = {},
) {
    val context = LocalContext.current
    val rescan by vm.rescanState.collectAsStateWithLifecycle()
    DisposableEffect(vm) { onDispose { vm.clearRescanResult() } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Rounded.ArrowBack,
                        "Back",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
    ) { inner ->
        LazyColumn(
            modifier =
                Modifier
                    .padding(inner)
                    .fillMaxSize(),
            contentPadding =
                androidx.compose.foundation.layout.PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 8.dp,
                    bottom = 160.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // ---- Accent color ----
            item {
                SettingsRow(
                    title = "Accent color",
                    subtitle = "Choose the app's highlight color",
                    onClick = onAccentColor,
                )
            }

            // ---- Manage tabs ----
            item {
                SettingsRow(
                    title = "Manage tabs",
                    subtitle = "Choose which tabs appear and their order",
                    onClick = onManageTabs,
                )
            }

            // ---- Sleep timer ----
            item {
                SettingsRow(
                    title = "Sleep timer",
                    subtitle = "Pause music automatically after a set time",
                    onClick = onSleepTimer,
                )
            }

            // ---- Crossfade ----
            item {
                SettingsRow(
                    title = "Crossfade",
                    subtitle = "Smoothly blend the end of one track into the next",
                    onClick = onCrossfade,
                )
            }

            // ---- Edge control bar ----
            item {
                SettingsRow(
                    title = "Edge control bar",
                    subtitle = "Replace the lock screen player with a slim edge bar",
                    onClick = onEdgeControlBar,
                )
            }

            // ---- Re-scan library ----
            item {
                SettingsRow(
                    title = "Re-scan library",
                    subtitle = rescanSubtitle(rescan),
                    onClick = { vm.rescanLibrary(context) },
                    trailing = {
                        if (rescan == RescanState.Running) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }

            // ---- About ----
            item {
                SettingsRow(
                    title = "About Simple Sound",
                    subtitle = "Version, credits & more",
                    onClick = onAbout,
                )
            }
        }
    }
}

private fun rescanSubtitle(state: RescanState): String =
    when (state) {
        RescanState.Idle -> "Pick up renamed, added or deleted audio files"
        RescanState.Running -> "Scanning your music…"
        RescanState.Failed -> "Couldn't read your music. Check the app's music permission."
        is RescanState.Done -> {
            val s = state.summary
            listOfNotNull(
                "${s.renamed} renamed".takeIf { s.renamed > 0 },
                "${s.added} added".takeIf { s.added > 0 },
                "${s.removed} removed".takeIf { s.removed > 0 },
            ).ifEmpty { listOf("Already up to date") }.joinToString(", ") + " · ${s.total} songs"
        }
    }

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    },
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

@Composable
private fun AccentSwatch(
    color: AccentColor,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(color.color)
                    .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.85f)),
                )
            }
        }
        Text(
            text = color.label,
            style = MaterialTheme.typography.labelSmall,
            color =
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}
